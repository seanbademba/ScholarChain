// Plugin versions come from the single ledger, project/Versions.scala. This file is part of the
// meta-build, so it cannot reference the Versions object. It reads the ledger text instead.
def ledgerVersion(projectDir: File, key: String): String = {
  val text = IO.read(projectDir / "Versions.scala")
  val pattern = ("""val\s+""" + key + """\s*=\s*"([^"]+)"""").r
  pattern
    .findFirstMatchIn(text)
    .map(_.group(1))
    .getOrElse(sys.error(s"project/Versions.scala has no entry for '$key'"))
}

def ledgerPlugin(org: String, name: String, key: String) =
  Def.setting {
    Defaults.sbtPluginExtra(
      org % name % ledgerVersion(baseDirectory.value, key),
      (pluginCrossBuild / sbtBinaryVersion).value,
      (update / scalaBinaryVersion).value
    )
  }

libraryDependencies += ledgerPlugin("org.scalameta", "sbt-scalafmt", "sbtScalafmt").value
libraryDependencies += ledgerPlugin("com.eed3si9n", "sbt-assembly", "sbtAssembly").value
