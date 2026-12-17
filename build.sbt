ThisBuild / scalaVersion := "2.13.18"
// Releases set the version from the tag (.github/workflows/package.yml).
ThisBuild / version := sys.env.getOrElse("PRESAGE_VERSION", "0.1.0-SNAPSHOT")
ThisBuild / organization := "io.github.azzs11"
ThisBuild / homepage := Some(url("https://github.com/azzs11/presage"))
ThisBuild / licenses := List("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0"))
ThisBuild / scmInfo := Some(
  ScmInfo(url("https://github.com/azzs11/presage"), "scm:git@github.com:azzs11/presage.git")
)

// GitHub Packages Maven registry; the token comes from the environment.
ThisBuild / publishTo := Some(
  "GitHub Packages" at "https://maven.pkg.github.com/azzs11/presage"
)
ThisBuild / credentials ++= sys.env
  .get("GITHUB_TOKEN")
  .map(Credentials("GitHub Package Registry", "maven.pkg.github.com", "azzs11", _))
  .toSeq
ThisBuild / publishMavenStyle := true

val chiselVersion = "7.17.0"

lazy val root = (project in file("."))
  .settings(
    name := "presage",
    libraryDependencies ++= Seq(
      "org.chipsalliance" %% "chisel" % chiselVersion,
      "org.scalatest" %% "scalatest" % "3.2.19" % Test
    ),
    scalacOptions ++= Seq(
      "-language:reflectiveCalls",
      "-deprecation",
      "-feature",
      "-Xcheckinit",
      "-Ymacro-annotations"
    ),
    addCompilerPlugin(
      "org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full
    )
  )
