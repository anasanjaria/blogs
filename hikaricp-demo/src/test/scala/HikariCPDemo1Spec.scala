import com.google.common.util.concurrent.ThreadFactoryBuilder
import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.HikariConfig
import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AsyncWordSpec

import java.sql.SQLTransientConnectionException
import java.time.LocalDateTime
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

class HikariCPDemo1Spec extends AsyncWordSpec with Matchers with BeforeAndAfterAll {

  private val databaseUrl = "postgresql://localhost:5432/demo"
  private val driver = "org.postgresql.Driver"
  private val connectionTimeoutInSeconds = 3
  private val maxConnections: Int = 1

  private val config = new HikariConfig()
  config.setJdbcUrl(s"jdbc:$databaseUrl")
  config.setUsername("postgres")
  config.setPassword("postgres")
  config.setDriverClassName(driver)
  config.setMaximumPoolSize(maxConnections)
  config.setConnectionTimeout(connectionTimeoutInSeconds * 1000)
  config.setPoolName("test-pool")

  private val ds = new HikariDataSource(config)

  private val executorServiceWithMoreThreadsThanConnections = Executors.newFixedThreadPool(maxConnections + 1, new ThreadFactoryBuilder().setNameFormat(s"thread-pool-a-%d").build())
  private val executionContextWithMoreThreadsThanConnections: ExecutionContext = ExecutionContext.fromExecutor(executorServiceWithMoreThreadsThanConnections)

  private val executorServiceWithSameThreadsAsConnections = Executors.newFixedThreadPool(maxConnections, new ThreadFactoryBuilder().setNameFormat(s"thread-pool-b-%d").build())
  private val executionContextWithSameThreadsAsConnections: ExecutionContext = ExecutionContext.fromExecutor(executorServiceWithSameThreadsAsConnections)

  // Same number of threads as connections, but at most `maxWaitingTasks` tasks may wait for a thread.
  // Executors.newFixedThreadPool has no parameter for this: its queue is unbounded.
  private val maxWaitingTasks: Int = 1
  private val executorServiceWithBoundedQueue = new ThreadPoolExecutor(
    maxConnections,
    maxConnections,
    0L,
    TimeUnit.MILLISECONDS,
    new ArrayBlockingQueue[Runnable](maxWaitingTasks),
    new ThreadFactoryBuilder().setNameFormat(s"thread-pool-c-%d").build()
  )
  private val executionContextWithBoundedQueue: ExecutionContext = ExecutionContext.fromExecutor(executorServiceWithBoundedQueue)

  override def afterAll(): Unit = {
    ds.close()
    executorServiceWithMoreThreadsThanConnections.shutdown()
    executorServiceWithSameThreadsAsConnections.shutdown()
    executorServiceWithBoundedQueue.shutdown()
  }

  private def executeQuery(sleepSeconds: Int)(executionContext: ExecutionContext): Future[String] = Future {
    val connection = ds.getConnection
    try {
      val stmt = connection.prepareStatement(s"SELECT pg_sleep($sleepSeconds)")
      stmt.execute()
      "success"
    } finally {
      connection.close()
    }
  }(executionContext)

  private def printWithThreadName(message: String): Unit = {
    val threadName = Thread.currentThread.getName
    println(s"${LocalDateTime.now} - [$threadName] - $message")
  }

  private def executeNamedQuery(name: String, sleepSeconds: Int)(executionContext: ExecutionContext): Future[String] = {
    printWithThreadName(s"$name: submitted")
    executeQuery(sleepSeconds)(executionContext).andThen {
      case result => printWithThreadName(s"$name: $result")
    }(ExecutionContext.parasitic)
  }

  "HikariTimeoutDemo" should {
    "throw an exception when there are more work ready for processing but unavailable connection blocks them" in {
      recoverToSucceededIf[SQLTransientConnectionException] {
        val computation1 = executeQuery(connectionTimeoutInSeconds)(executionContextWithMoreThreadsThanConnections)
        val computation2 = executeQuery(connectionTimeoutInSeconds)(executionContextWithMoreThreadsThanConnections)

        for {
          _ <- computation1
          _ <- computation2
        } yield ()
      }
    }
    "process computations successfully when there are more work but not ready for processing hence not waiting for connection to be available" in {
      val computation1 = executeQuery(connectionTimeoutInSeconds)(executionContextWithSameThreadsAsConnections)
      val computation2 = executeQuery(connectionTimeoutInSeconds)(executionContextWithSameThreadsAsConnections)

      for {
        r1 <- computation1
        r2 <- computation2
      } yield {
        r1 mustBe "success"
        r2 mustBe "success"
      }
    }
    "reject a computation immediately when the task queue is full, instead of letting it wait" in {
      // 1 thread and room for 1 waiting task, so the third task has no place to go.
      val running = executeNamedQuery("task-a", sleepSeconds = 2)(executionContextWithBoundedQueue)  // gets the thread
      val waiting = executeNamedQuery("task-b", sleepSeconds = 2)(executionContextWithBoundedQueue)  // waits in the queue
      val rejected = executeNamedQuery("task-c", sleepSeconds = 2)(executionContextWithBoundedQueue) // queue is full

      // task-c has already failed, while task-a is still running. It never asks for a connection.
      running.isCompleted mustBe false
      rejected.isCompleted mustBe true

      for {
        error <- rejected.failed
        r1 <- running
        r2 <- waiting
      } yield {
        error mustBe a[RejectedExecutionException]
        r1 mustBe "success"
        r2 mustBe "success"
      }
    }
  }
}
