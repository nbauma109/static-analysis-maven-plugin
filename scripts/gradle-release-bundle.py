#!/usr/bin/env python3
"""Validate and assemble the two Gradle publications for Central."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parents[1]
POM = ROOT / "pom.xml"
STAGING = ROOT / "gradle-plugin/build/central-staging"
BUNDLE = ROOT / "gradle-plugin/build/central-bundle.zip"
NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
GROUP = "io.github.nbauma109"
ARTIFACT = "static-analysis-gradle-plugin"
MARKER_GROUP = "io.github.nbauma109.static-analysis"
MARKER_ARTIFACT = MARKER_GROUP + ".gradle.plugin"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def pom_value(element, path):
    return element.findtext(path, namespaces=NAMESPACE)


def project_version():
    version = pom_value(ET.parse(POM).getroot(), "m:version")
    require(version, "The root Maven project must declare its version.")
    return version


def release_version(version):
    require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version),
            "Expected a stable major.minor.patch release version: " + version)
    return version


def prepare_validation():
    version = project_version()
    candidate = release_version(version.removesuffix("-SNAPSHOT"))
    if version != candidate:
        source = POM.read_text(encoding="utf-8")
        original = "<version>" + version + "</version>"
        require(original in source, "Cannot locate the root Maven version.")
        POM.write_text(source.replace(original, "<version>" + candidate + "</version>", 1),
                       encoding="utf-8")
    require(project_version() == candidate, "Local release version preparation failed.")
    print(candidate)


def publication_directory(group, artifact, version):
    return STAGING.joinpath(*group.split("."), artifact, version)


def validate_pom(path, group, artifact, version, packaging):
    require(path.is_file(), "Missing publication: " + str(path))
    element = ET.parse(path).getroot()
    for field, expected in (("groupId", group), ("artifactId", artifact), ("version", version)):
        require(pom_value(element, "m:" + field) == expected,
                "Unexpected " + field + " in " + str(path))
    require((pom_value(element, "m:packaging") or "jar") == packaging,
            "Unexpected packaging in " + str(path))
    for field in ("m:name", "m:description", "m:url",
                  "m:licenses/m:license/m:name", "m:licenses/m:license/m:url",
                  "m:developers/m:developer/m:name", "m:scm/m:connection",
                  "m:scm/m:developerConnection", "m:scm/m:url"):
        require(pom_value(element, field), "Missing " + field + " in " + str(path))
    return element


def validate_archives(directory, stem):
    with ZipFile(directory / (stem + ".jar")) as archive:
        for name in (
                "META-INF/gradle-plugins/" + MARKER_GROUP + ".properties",
                "META-INF/LICENSE", "META-INF/COPYRIGHT.md",
                "META-INF/ECLIPSE-JDT-LINKING-EXCEPTION.md", "META-INF/THIRD_PARTY_NOTICES.md"):
            require(name in archive.namelist(), "Missing Gradle archive entry: " + name)
    with ZipFile(directory / (stem + "-sources.jar")) as archive:
        require("io/github/nbauma109/staticanalysis/StaticAnalysisGradlePlugin.java"
                in archive.namelist(), "Missing Gradle plugin source.")
    with ZipFile(directory / (stem + "-javadoc.jar")) as archive:
        require("index.html" in archive.namelist(), "Missing generated Gradle Javadoc.")


def publication_files(version):
    implementation = publication_directory(GROUP, ARTIFACT, version)
    marker = publication_directory(MARKER_GROUP, MARKER_ARTIFACT, version)
    stem = ARTIFACT + "-" + version
    marker_stem = MARKER_ARTIFACT + "-" + version
    implementation_pom = implementation / (stem + ".pom")
    marker_pom = marker / (marker_stem + ".pom")
    validate_pom(implementation_pom, GROUP, ARTIFACT, version, "jar")
    marker_model = validate_pom(marker_pom, MARKER_GROUP, MARKER_ARTIFACT, version, "pom")
    dependencies = marker_model.findall("m:dependencies/m:dependency", NAMESPACE)
    require(len(dependencies) == 1, "The Gradle marker must reference exactly one implementation.")
    for field, expected in (("groupId", GROUP), ("artifactId", ARTIFACT), ("version", version)):
        require(pom_value(dependencies[0], "m:" + field) == expected,
                "The Gradle marker references an incorrect " + field)
    files = [implementation / (stem + suffix) for suffix in
             (".pom", ".jar", "-sources.jar", "-javadoc.jar", ".module")]
    files.append(marker_pom)
    for path in files:
        require(path.is_file() and path.stat().st_size > 0, "Missing or empty artifact: " + str(path))
    metadata = json.loads((implementation / (stem + ".module")).read_text(encoding="utf-8"))
    require(metadata["component"]["version"] == version, "Gradle module metadata version mismatch.")
    validate_archives(implementation, stem)
    return files


def assemble_bundle(verify_signatures):
    version = release_version(project_version())
    files = publication_files(version)
    with ZipFile(BUNDLE, "w", compression=ZIP_DEFLATED) as archive:
        for path in files:
            signature = Path(str(path) + ".asc")
            require(signature.is_file() and signature.stat().st_size > 0,
                    "Missing signature: " + str(signature))
            if verify_signatures:
                subprocess.run(["gpg", "--batch", "--verify", str(signature), str(path)], check=True)
            data = path.read_bytes()
            name = path.relative_to(STAGING).as_posix()
            archive.writestr(name, data)
            archive.write(signature, name + ".asc")
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                checksum = hashlib.new(algorithm, data).hexdigest()
                existing = Path(str(path) + "." + algorithm)
                if existing.exists():
                    require(existing.read_text(encoding="utf-8").strip() == checksum,
                            "Checksum mismatch: " + str(existing))
                archive.writestr(name + "." + algorithm, checksum)
    print("Validated Gradle implementation and marker " + version + ": " + str(BUNDLE))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_mutually_exclusive_group(required=True)
    actions.add_argument("--version", help="Verify the release tag against the root Maven version.")
    actions.add_argument("--print-version", action="store_true")
    actions.add_argument("--prepare-validation", action="store_true")
    actions.add_argument("--bundle", action="store_true")
    parser.add_argument("--verify-signatures", action="store_true")
    arguments = parser.parse_args()
    if arguments.version is not None:
        require(release_version(project_version()) == arguments.version,
                "Release tag does not match the shared project version.")
    elif arguments.print_version:
        print(project_version())
    elif arguments.prepare_validation:
        prepare_validation()
    else:
        assemble_bundle(arguments.verify_signatures)


if __name__ == "__main__":
    main()
