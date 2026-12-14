"""Read-only preflight: identify Google's stable x86_64 emulator without installing it."""
import hashlib
import re
from urllib.request import urlopen
from xml.etree import ElementTree


def stable_archives(root):
    packages = {}
    for package in root.findall("remotePackage[@path='emulator']"):
        channel = package.find("channelRef")
        revision = package.find("revision")
        if (channel is not None and channel.get("ref") != "channel-0") or revision.find("preview") is not None:
            continue
        version = tuple(int(revision.findtext(part, "0")) for part in ("major", "minor", "micro"))
        packages[version] = package
    if not packages:
        raise ValueError("No stable emulator in Google's SDK repository")
    version = max(packages)
    archives = {}
    for arch in packages[version].findall("archives/archive"):
        host = arch.findtext("host-os")
        name = arch.findtext("complete/url", "")
        if host not in ("linux", "windows") or not re.fullmatch(rf"emulator-{host}_x64-[0-9]+\.zip", name):
            continue
        checksum = arch.findtext("complete/checksum", "")
        if host in archives or not re.fullmatch(r"(?:[a-fA-F0-9]{40}|[a-fA-F0-9]{64})", checksum):
            raise ValueError(f"Ambiguous archive or missing checksum for {host}")
        archives[host] = (name, checksum.lower())
    for host in ("linux", "windows"):
        if host not in archives:
            raise ValueError(f"No stable x86_64 archive for {host}")
    return ".".join(map(str, version)), archives


def verified_sha256(stream, published):
    sha256 = hashlib.sha256()
    check = hashlib.sha1() if len(published) == 40 else sha256
    while block := stream.read(1024 * 1024):
        sha256.update(block)
        if check is not sha256:
            check.update(block)
    if check.hexdigest() != published:
        raise ValueError("Archive did not match the published checksum")
    return sha256.hexdigest()


if __name__ == "__main__":
    repository = "https://dl.google.com/android/repository/"
    with urlopen(repository + "repository2-3.xml", timeout=60) as response:
        revision, archives = stable_archives(ElementTree.parse(response).getroot())
    print(f"stableRevision={revision}")
    for host, (name, checksum) in sorted(archives.items()):
        print(f"{host} archive={name} publishedChecksum={checksum}")
    # scripts/lib/test-avds.json pins each host's archive by its SHA-256.
    for host, (name, checksum) in sorted(archives.items()):
        with urlopen(repository + name, timeout=600) as response:
            print(f"{host} sha256={verified_sha256(response, checksum)}")
