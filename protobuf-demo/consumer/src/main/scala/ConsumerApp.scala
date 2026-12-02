import demo.v1.user.User

import java.nio.file.{Files, Paths}

// The consumer still runs the old v1 schema. It keeps working, but it
// cannot tell a missing age from an age of 0: both read as 0.
object ConsumerApp extends App {
  for (file <- Seq("target/user-without-age.bin", "target/user-with-age-zero.bin")) {
    val user = User.parseFrom(Files.readAllBytes(Paths.get(file)))
    println(s"$file -> userId=${user.userId}, name=${user.name}, age=${user.age}")
  }
}
