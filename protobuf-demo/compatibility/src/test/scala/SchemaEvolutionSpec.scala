import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpec

import demo.v1.user.{User => UserV1}
import demo.v2.user.{User => UserV2}

class SchemaEvolutionSpec extends AnyWordSpec with Matchers {

  "An old consumer (v1)" should {
    "read messages from the new producer (v2)" in {
      val bytes = UserV2(userId = 42, fullName = "Foo Bar", age = Some(30)).toByteArray

      val user = UserV1.parseFrom(bytes)

      user.userId must be(42)
      user.name must be("Foo Bar") // renamed field: same number, same value
      user.age must be(30)
    }

    "not be able to tell a missing age from an age of 0" in {
      val missing = UserV1.parseFrom(UserV2(userId = 1, age = None).toByteArray)
      val zero = UserV1.parseFrom(UserV2(userId = 1, age = Some(0)).toByteArray)

      missing.age must be(0)
      zero.age must be(0)
    }
  }

  "A new consumer (v2)" should {
    "read messages from an old producer (v1)" in {
      val bytes = UserV1(userId = 42, name = "Foo Bar", age = 30).toByteArray

      val user = UserV2.parseFrom(bytes)

      user.fullName must be("Foo Bar")
      user.age must be(Some(30))
    }

    "read an old producer's age of 0 as missing, because plain fields don't send default values" in {
      val bytes = UserV1(userId = 42, age = 0).toByteArray

      UserV2.parseFrom(bytes).age must be(None)
    }

    "tell a missing age from an age of 0" in {
      val missing = UserV2(userId = 1, age = None)
      val zero = UserV2(userId = 1, age = Some(0))

      UserV2.parseFrom(missing.toByteArray).age must be(None)
      UserV2.parseFrom(zero.toByteArray).age must be(Some(0))
      zero.toByteArray.length must be > missing.toByteArray.length // 0 is now sent
    }
  }
}
