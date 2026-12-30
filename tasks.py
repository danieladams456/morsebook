"""Shared verification tasks for local development and CI."""

import os
import re
import signal
from contextlib import contextmanager
from pathlib import Path
from shlex import quote

from invoke import Exit, task


def required(c, command, **kwargs):
    # A user-level run.warn must never turn a failed gate or device guard into success.
    return c.run(command, warn=False, **kwargs)


def gradle(c, targets, offline):
    flags = "--offline " if offline else ""
    required(c, f"./gradlew {flags}{targets}")


def require_catalog_python(c):
    with c.cd("tools/catalog"):
        if not c.run("python3 -c 'from morsebook.v1 import book_pb2, snapshot_pb2'", warn=True):
            raise Exit("Install the catalog requirements and generate both bindings (see README.md).")


@task
def fixtures(c, offline=False):
    """Test the runner, Gradle catalog resolution and Python catalog fixtures."""
    require_catalog_python(c)
    required(c, "python3 -m unittest test_tasks")
    gradle(c, ":buildSrc:test", offline)
    with c.cd("tools/catalog"):
        required(c, "python3 -m unittest")


@task
def checks(c, offline=False):
    """Run module checks, validate the reader, assemble debug and compare the pin."""
    require_catalog_python(c)
    if not c.run("python3 -c 'import numpy'", warn=True):
        raise Exit("Install validator/requirements-dev.txt in the active Python environment.")
    gradle(c, "check :core:validateCatalog :app:assembleDebug --continue", offline)
    required(c, "python3 tools/catalog/verify_pin.py catalog/build/generated/offlineCatalog/catalog.pb.gz")


@task
def screenshots(c, offline=False):
    """Verify Compose screenshots independently (paused from host/CI until #104)."""
    gradle(c, ":app:testDebugScreenshotTestDefaultTestSuite", offline)


@task
def host(c, offline=False):
    """Run all active host checks without a device. Use --offline with warm caches."""
    fixtures(c, offline)
    checks(c, offline)


def output(c, command):
    return required(c, command, hide="out").stdout.strip()


def terminate(signum, frame):
    raise SystemExit(128 + signum)


@contextmanager
def emulator(c):
    """Stop only the emulator started by this run, including on interruption."""
    serial = os.getenv("ANDROID_SERIAL")
    if serial:
        if not re.fullmatch(r"emulator-[0-9]+", serial):
            raise Exit("Use a disposable emulator for this suite.")
        yield serial
        return

    avd = "morsebook-pixel6-api34"
    serial = "emulator-5554"
    if any(line.startswith(serial + "\t") for line in output(c, "adb devices").splitlines()):
        raise Exit(f"Set ANDROID_SERIAL={serial} to use the running emulator, or stop it first.")

    previous = signal.signal(signal.SIGTERM, terminate)
    try:
        required(c, f"android emulator start {avd}")
        if output(c, f"adb -s {serial} emu avd name").partition("\n")[0].strip() != avd:
            raise Exit(f"Expected {avd} at {serial}.")
        yield serial
    finally:
        signal.signal(signal.SIGTERM, previous)
        c.run(f"android emulator stop {avd}", warn=True)


def prepare_device(c, serial):
    devices = output(c, "adb devices -l")
    transports = [
        field.removeprefix("transport_id:")
        for line in devices.splitlines()
        if line.split()[:2] == [serial, "device"]
        for field in line.split()[2:]
        if field.startswith("transport_id:")
    ]
    if len(transports) != 1 or not re.fullmatch("[0-9]+", transports[0]):
        raise Exit(f"No unique active ADB transport for {serial}.")
    shell = f"adb -t {transports[0]} shell"
    boot_id = output(c, f"{shell} cat /proc/sys/kernel/random/boot_id")
    if not re.fullmatch("[0-9a-f-]{36}", boot_id):
        raise Exit("Could not verify the emulator boot ID.")
    if (output(c, f"{shell} getprop ro.build.version.sdk") != "34"
            or output(c, f"{shell} wm size") != "Physical size: 1080x2400"
            or output(c, f"{shell} wm density") != "Physical density: 420"):
        raise Exit("Use the Pixel 6 API 34 emulator profile at 1080x2400 and 420 dpi.")

    for command in (
        "settings put system accelerometer_rotation 0",
        "settings put system user_rotation 0",
        "settings put system font_scale 1.0",
        "settings put global window_animation_scale 0",
        "settings put global transition_animation_scale 0",
        "settings put global animator_duration_scale 0",
        "cmd connectivity airplane-mode enable",
        "svc wifi disable",
        "input keyevent KEYCODE_WAKEUP",
        "wm dismiss-keyguard",
        # Match CI's notification mute on API 34.
        "service call audio 10 i32 5 i32 -100 i32 2 s16 com.android.shell",
    ):
        required(c, f"{shell} {command}")
    return shell, boot_id


def reset_app(c, shell, boot_id, action):
    # Check inside the same device shell in case an ADB restart reused the transport ID.
    package = "com.github.danieladams456.morsebook"
    script = f"""
        if [ "$(cat /proc/sys/kernel/random/boot_id)" != "{boot_id}" ]; then
            echo "Emulator changed during the test run." >&2
            exit 1
        fi
        if pm path {package} >/dev/null; then
            pm {action} {package}
        fi
    """
    required(c, f"{shell} {quote(script)}")


@task
def instrumentation(c, serial=""):
    """Run Android tests on an already prepared emulator."""
    serial = serial or output(c, "adb get-serialno")
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise Exit("Use a disposable emulator for this suite.")
    required(c, "./gradlew :app:connectedDebugAndroidTest", env={"ANDROID_SERIAL": serial})


@task
def audio(c):
    """Validate the instrumentation captures and record the measurements."""
    evidence = Path("build/device-evidence")
    evidence.mkdir(parents=True, exist_ok=True)
    with (evidence / "audio.txt").open("w") as report:
        result = required(c, "python3 app/tools/verify_audio_fixture.py build/device-evidence/ae-t.wav",
                          out_stream=report)
    print(result.stdout, end="")


@task
def device(c):
    """Run instrumentation, audio, process loss and Maestro on a disposable emulator."""
    if output(c, "maestro --version") != "2.13.0":
        raise Exit("Use Maestro 2.13.0 for the installed-app journeys.")
    with emulator(c) as serial:
        shell, boot_id = prepare_device(c, serial)
        env = {"ANDROID_SERIAL": serial}
        reset_app(c, shell, boot_id, "clear")
        instrumentation(c, serial)
        audio(c)
        reset_app(c, shell, boot_id, "uninstall")
        required(c, "./gradlew -PdeviceFixtures :app:installDebug :app:verifyDebugCatalog", env=env)
        required(c, f"python3 app/src/deviceTest/process_loss.py adb {serial} "
                    "> build/device-evidence/process-loss.txt", env=env)
        required(c, f"maestro --device {serial} test --format junit --output build/maestro.xml "
                    "--test-output-dir build/maestro-results .maestro/", env=env)


@task
def full(c):
    """Run the host suite followed by the disposable emulator journeys."""
    host(c)
    device(c)
