import demo.v2.user.User

import java.nio.file.{Files, Paths}

// The producer has moved to the v2 schema.
object ProducerApp extends App {
  private val withoutAge = User(userId = 42, fullName = "Foo Bar", age = None)
  private val withAgeZero = User(userId = 43, fullName = "Baby Bar", age = Some(0))

  Files.createDirectories(Paths.get("target"))
  Files.write(Paths.get("target/user-without-age.bin"), withoutAge.toByteArray)
  Files.write(Paths.get("target/user-with-age-zero.bin"), withAgeZero.toByteArray)

  println(s"Wrote: $withoutAge")
  println(s"Wrote: $withAgeZero")
}
