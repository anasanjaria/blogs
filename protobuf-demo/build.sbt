import xerial.sbt.pack.PackPlugin._

name := "ProtobufDemo"

version := "1.0"

scalaVersion := "2.13.16"

// Each schema version lives in its own folder and proto package
// (demo.v1, demo.v2), so the compatibility tests can load both at once.
def protoSourcesFrom(dir: String) = Seq(
  Compile / PB.protoSources := Seq((ThisBuild / baseDirectory).value / dir)
)

val commonSettings = Seq(
  scalaVersion := "2.13.16",
  libraryDependencies ++= Seq(
    "org.scalatest" %% "scalatest" % "3.2.19" % Test,
    "com.thesamet.scalapb" %% "scalapb-runtime" % scalapb.compiler.Version.scalapbVersion % "protobuf"
  ),
  Compile / PB.targets := Seq(
    scalapb.gen() -> (Compile / sourceManaged).value / "scalapb"
  )
)

lazy val root = (project in file("."))
  .aggregate(producer, consumer, compatibility)
  .settings(
    name := "ProtobufDemo"
  )

// New schema (v2)
lazy val producer = (project in file("producer"))
  .settings(
    commonSettings,
    protoSourcesFrom("protobuf/v2"),
    name := "producer",
    packSettings,
    packMain := Map("producer" -> "ProducerApp")
  )

// Old schema (v1), still deployed by another team
lazy val consumer = (project in file("consumer"))
  .settings(
    commonSettings,
    protoSourcesFrom("protobuf/v1"),
    name := "consumer",
    packSettings,
    packMain := Map("consumer" -> "ConsumerApp")
  )

// Both schemas, to test compatibility in both directions
lazy val compatibility = (project in file("compatibility"))
  .settings(
    commonSettings,
    protoSourcesFrom("protobuf"),
    name := "compatibility"
  )
