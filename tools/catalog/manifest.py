"""Schema 1 catalog release metadata, shared by the builder and publisher."""

from datetime import datetime
import hashlib
import re

REPO = "danieladams456/morsebook"


def url(version):
    return f"https://github.com/{REPO}/releases/download/catalog-{version}/catalog.pb.gz"


def validate(pin):
    version = pin["version"]
    if not re.fullmatch(r"[0-9]{4}\.[0-9]{2}\.[0-9]{2}\.[1-9][0-9]*", version):
        raise ValueError("Invalid catalog version")
    datetime.strptime(version.rsplit(".", 1)[0], "%Y.%m.%d")
    providers = pin["providers"]
    if (type(pin["schemaVersion"]) is not int or pin["schemaVersion"] != 1
            or pin["url"] != url(version) or not re.fullmatch("[a-f0-9]{64}", pin["sha256"])
            or set(providers) != {"gutenberg", "standardEbooks"}
            or any(type(n) is not int or n <= 0 for n in
                   [pin["entries"], pin["editions"], pin["compressedBytes"], *providers.values()])
            or sum(providers.values()) != pin["editions"] or pin["entries"] > pin["editions"]):
        raise ValueError("Invalid catalog manifest")
    return pin


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def create(version, asset, stats):
    counts = dict(gutenberg=stats["gutenberg"], standardEbooks=stats["standard_ebooks"])
    return validate(dict(version=version, schemaVersion=1, url=url(version), sha256=digest(asset),
                         compressedBytes=asset.stat().st_size, entries=stats["groups"],
                         editions=stats["editions"], providers=counts))
