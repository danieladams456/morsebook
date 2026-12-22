"""Compare the shared book schema against the PR base using the project's protoc."""

from pathlib import Path
import subprocess
import sys
import tempfile

from google.protobuf.descriptor_pb2 import FileDescriptorSet

SCHEMA = Path("core/src/main/proto/morsebook/v1/book.proto")


def descriptor(protoc, source):
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "book.proto"
        path.write_bytes(source)
        subprocess.run([protoc, "--descriptor_set_out=book.bin", path.name], cwd=directory, check=True)
        return FileDescriptorSet.FromString(path.with_suffix(".bin").read_bytes()).file[0]


def types(parent, prefix):
    for enum in parent.enum_type:
        yield prefix + enum.name, enum
    messages = parent.message_type if hasattr(parent, "message_type") else parent.nested_type
    for message in messages:
        yield prefix + message.name, message
        yield from types(message, prefix + message.name + ".")


def compare(base, current):
    updated = dict(types(current, current.package + "."))
    previous = dict(types(base, base.package + "."))
    for name, old in previous.items():
        new = updated.get(name)
        # A retired nested enum has no wire representation of its own. Its
        # fields must independently pass the reserved-number check below.
        if new is None and hasattr(old, "value") and any(
                f.type_name == "." + name for t in previous.values() for f in getattr(t, "field", ())):
            continue
        if type(new) is not type(old):
            raise ValueError(f"Removed or changed type {name}")
        for reserved in old.reserved_range:
            if not any(r.start <= reserved.start and r.end >= reserved.end for r in new.reserved_range):
                raise ValueError(f"Lost reservation in {name}")
        if not set(old.reserved_name).issubset(new.reserved_name):
            raise ValueError(f"Lost reserved name in {name}")
        if hasattr(old, "field"):
            def fields(message):
                return {(f.number, f.name, f.type, f.type_name, f.label) for f in message.field}
            missing = {field for field in fields(old) - fields(new)
                       if not any(r.start <= field[0] < r.end for r in new.reserved_range)}
        else:
            missing = {(v.number, v.name) for v in old.value} - {(v.number, v.name) for v in new.value}
        if missing:
            raise ValueError(f"Removed, renumbered or changed {name}: {missing}")


if __name__ == "__main__":
    protoc, base = sys.argv[1:]
    previous = subprocess.check_output(["git", "show", f"{base}:{SCHEMA}"])
    current = SCHEMA.read_bytes()
    if previous != current:
        compare(descriptor(protoc, previous), descriptor(protoc, current))
