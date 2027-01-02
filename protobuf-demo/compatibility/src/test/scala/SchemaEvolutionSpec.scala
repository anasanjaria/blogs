import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpec

import demo.v1.user.{User => OldUser}
import demo.v2.user.{User => NewUser}

// Servers are usually updated first, so the new server has to work with old clients.
// Who encodes and who decodes depends on the direction:
//   response: the new server encodes, the old client decodes
//   request:  the old client encodes, the new server decodes
class SchemaEvolutionSpec extends AnyWordSpec with Matchers {

  // Only `age` is set in these messages, so the bytes show exactly what is sent for it.
  // 18 = field number 3, sent as a varint; the second byte is the value.
  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"$b%02X").mkString(" ")

  "A response from a new server to an old client" should {
    "keep an age of 42" in {
      val bytes = NewUser(age = Some(42)).toByteArray

      hex(bytes) must be("18 2A")
      OldUser.parseFrom(bytes).age must be(42)
    }

    "keep an age of 0" in {
      val bytes = NewUser(age = Some(0)).toByteArray

      hex(bytes) must be("18 00") // with `optional`, a 0 is sent
      OldUser.parseFrom(bytes).age must be(0)
    }

    "show an age that is not set as 0" in {
      val bytes = NewUser(age = None).toByteArray

      hex(bytes) must be("") // nothing is sent
      OldUser.parseFrom(bytes).age must be(0) // the old client can't see the difference
    }

    "keep the value of a renamed field" in {
      val bytes = NewUser(fullName = "Foo Bar").toByteArray

      OldUser.parseFrom(bytes).name must be("Foo Bar") // same field number, other name
    }
  }

  "A response from a new server to an updated client" should {
    "tell an age that is not set from an age of 0" in {
      NewUser.parseFrom(NewUser(age = None).toByteArray).age must be(None)
      NewUser.parseFrom(NewUser(age = Some(0)).toByteArray).age must be(Some(0))
    }
  }

  "A request from an old client to a new server" should {
    "keep an age of 42" in {
      val bytes = OldUser(age = 42).toByteArray

      hex(bytes) must be("18 2A")
      NewUser.parseFrom(bytes).age must be(Some(42))
    }

    "lose an age of 0, because a plain field doesn't send it" in {
      val bytes = OldUser(age = 0).toByteArray

      hex(bytes) must be("")
      NewUser.parseFrom(bytes).age must be(None)
    }
  }
}
