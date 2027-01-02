# Protobuf schema evolution in Scala: renaming fields and `optional`

A producer and a consumer that run **different versions** of the same protobuf schema, plus tests
that prove the two versions stay compatible in both directions.

The scenario: a service exposes a `User` message that another team's service consumes. A plain
proto3 `int32 age` returns `0` when the field is missing, so the consumer cannot tell "no age sent"
from "age is 0". The fix is to mark the field `optional`. The question is whether that change (and
a field rename) can roll out without breaking the team that still runs the old schema.

## The two schema versions

| | [`protobuf/v1/user.proto`](protobuf/v1/user.proto) (old, consumer) | [`protobuf/v2/user.proto`](protobuf/v2/user.proto) (new, producer) |
|---|---|---|
| Field 1 | `int32 user_id = 1` | `int32 user_id = 1` |
| Field 2 | `string name = 2` | `string full_name = 2` (renamed) |
| Field 3 | `int32 age = 3` | `optional int32 age = 3` |
| ScalaPB type of `age` | `Int` (missing → `0`) | `Option[Int]` (missing → `None`, zero → `Some(0)`) |

## 1. Renaming a field

Protobuf identifies fields on the wire by their **number**, not their name. Renaming `name` to
`full_name` while keeping number `2` is not a breaking change: an old reader still gets the value
in `name`. Changing or reusing a field number would break it.

## 2. Making a field `optional`

In proto3, a plain scalar field does not track presence: a field that was never set and a field
set to its default (`0`, `""`, `false`) are both sent as *nothing*, and both read back as the
default. Adding `optional` makes protobuf track presence, and ScalaPB generates an `Option`.

Changing `int32 age = 3` to `optional int32 age = 3` is wire-compatible:

- **Response (new server → old client):** keeps working, but the old client still reads both a
  missing age and an age of `0` as `0`. It can tell them apart only after it updates its schema.
- **Request (old client → new server):** keeps working, but an old client never sends `0` for a
  plain field, so the new server reads it as `None`. Until all clients are updated, treat `None`
  as "maybe `0`".

In this demo, the producer plays the new server and the consumer plays the old client.

The presence or absence of the field can change application semantics, so the consumer code
that reads `age` needs a decision for `None`.

## Tests

[`SchemaEvolutionSpec`](compatibility/src/test/scala/SchemaEvolutionSpec.scala) loads both schema
versions side by side (packages `demo.v1` and `demo.v2`). It checks both directions above,
including the exact bytes that are sent for `age`.

```bash
sbt test
```

## Running the producer and consumer

```bash
sbt pack
./producer/target/pack/bin/producer   # v2: writes a user without an age and a user with age 0
./consumer/target/pack/bin/consumer   # v1: reads both, and sees age=0 for both
```

## Project layout

- `protobuf/v1`, `protobuf/v2`: the two schema versions
- `producer`: generates classes from v2
- `consumer`: generates classes from v1
- `compatibility`: generates classes from both, and holds the tests

sbt generates the Scala classes from the `.proto` files at build time (ScalaPB with `sbt-protoc`).

## Video Demonstration

*Note: The following video demonstration is presented in **Urdu**. It walks through the same two
changes, renaming and `optional`, with an earlier version of this code.*

[Watch the demo on YouTube](https://youtu.be/G_0aAKUuIY4)
