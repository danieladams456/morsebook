import os
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from invoke import Context, Exit

import tasks


class TaskTests(unittest.TestCase):
    def setUp(self):
        self.context = Context()
        self.run_command = self.enterContext(patch.object(self.context, "run"))
        self.enterContext(patch.dict(os.environ, {}, clear=True))

    def commands(self):
        return [call.args[0] for call in self.run_command.call_args_list]

    def test_host_order_and_offline_flags(self):
        for offline in (False, True):
            with self.subTest(offline=offline):
                self.run_command.reset_mock()
                tasks.host(self.context, offline=offline)
                commands = self.commands()
                stages = [
                    ":buildSrc:test",
                    "-m unittest",
                    ":core:validateCatalog",
                    "verify_pin.py",
                ]
                ordered = [stage for command in commands for stage in stages if stage in command and "test_tasks" not in command]
                self.assertEqual(ordered, stages)
                gradle = [command for command in commands if "gradlew" in command]
                self.assertEqual(len(gradle), 2)
                for command in gradle:
                    self.assertEqual("--offline" in command.split(), offline)
                self.assertFalse(any("testDebugScreenshotTest" in command for command in commands))
                self.assertFalse(any("adb " in command or "maestro " in command for command in commands))

    def test_screenshots_standalone_and_offline_flag(self):
        for offline in (False, True):
            with self.subTest(offline=offline):
                self.run_command.reset_mock()
                tasks.screenshots(self.context, offline=offline)
                commands = self.commands()
                self.assertEqual(len(commands), 1)
                self.assertIn(":app:testDebugScreenshotTestDefaultTestSuite", commands[0])
                self.assertEqual("--offline" in commands[0].split(), offline)
                self.assertIs(self.run_command.call_args.kwargs["warn"], False)

    def test_required_commands_override_ambient_warn(self):
        self.context.config.run.warn = True
        tasks.host(self.context)
        for invocation in self.run_command.call_args_list:
            if not invocation.args[0].startswith("python3 -c"):
                self.assertIs(invocation.kwargs["warn"], False)

    def test_full_stops_on_host_failure(self):
        self.run_command.side_effect = RuntimeError("host failure")
        with self.assertRaisesRegex(RuntimeError, "host failure"):
            tasks.full(self.context)
        self.run_command.assert_called_once()

    def emulator_command(self, command, **kwargs):
        output = {
            "maestro --version": "2.13.0\n",
            "adb devices": "List of devices attached\n",
            "adb -s emulator-5554 emu avd name": "morsebook-pixel6-api34\nOK\n",
        }
        return SimpleNamespace(stdout=output.get(command, ""))

    def test_owned_emulator_stops_on_failure(self):
        self.run_command.side_effect = self.emulator_command
        with self.assertRaisesRegex(RuntimeError, "device failure"):
            with tasks.emulator(self.context) as serial:
                self.assertEqual(serial, "emulator-5554")
                raise RuntimeError("device failure")
        self.assertIn("android emulator start morsebook-pixel6-api34", self.commands())
        self.assertEqual(self.commands()[-1], "android emulator stop morsebook-pixel6-api34")

    def test_external_emulator_left_running(self):
        self.run_command.side_effect = self.emulator_command
        os.environ["ANDROID_SERIAL"] = "emulator-5556"
        with tasks.emulator(self.context) as serial:
            self.assertEqual(serial, "emulator-5556")
        self.assertFalse(any("android emulator" in command for command in self.commands()))

    def test_refuses_physical_device(self):
        os.environ["ANDROID_SERIAL"] = "physical-device"
        with self.assertRaises(Exit):
            with tasks.emulator(self.context):
                self.fail("Accepted a physical device")
        self.run_command.assert_not_called()

    def test_standalone_instrumentation_requires_an_emulator(self):
        self.run_command.return_value.stdout = "physical-device\n"
        with self.assertRaises(Exit):
            tasks.instrumentation(self.context)
        self.assertEqual(self.commands(), ["adb get-serialno"])

    def test_refuses_occupied_serial(self):
        self.run_command.return_value.stdout = "emulator-5554\tdevice\n"
        with self.assertRaises(Exit):
            with tasks.emulator(self.context):
                self.fail("Accepted an occupied serial")
        self.assertEqual(self.commands(), ["adb devices"])

    def test_device_journeys_and_reset_guards(self):
        boot_id = "12345678-1234-1234-1234-123456789abc"
        shell = "adb -t 7 shell"
        responses = {
            "adb devices -l": "emulator-5554 device transport_id:7",
            f"{shell} cat /proc/sys/kernel/random/boot_id": boot_id,
            f"{shell} getprop ro.build.version.sdk": "34",
            f"{shell} wm size": "Physical size: 1080x2400",
            f"{shell} wm density": "Physical density: 420",
        }

        def run(command, **kwargs):
            if command in responses:
                return SimpleNamespace(stdout=responses[command])
            return self.emulator_command(command, **kwargs)

        self.run_command.side_effect = run
        with patch("tasks.Path.mkdir"), patch("tasks.Path.open"):
            tasks.device(self.context)
        commands = self.commands()
        steps = [
            "pm clear", ":app:connectedDebugAndroidTest", "verify_audio_fixture.py",
            "pm uninstall", ":app:installDebug", "process_loss.py", "maestro --device",
        ]
        self.assertEqual([step for cmd in commands for step in steps if step in cmd], steps)
        for invocation in self.run_command.call_args_list:
            command = invocation.args[0]
            if "pm clear" in command or "pm uninstall" in command:
                self.assertIs(invocation.kwargs["warn"], False)
                self.assertTrue(command.startswith(shell))
                self.assertIn(f'if [ "$(cat /proc/sys/kernel/random/boot_id)" != "{boot_id}" ]; then', command)
                self.assertLess(command.index("exit 1"), command.index("pm path"))
        self.assertEqual(commands[-1], "android emulator stop morsebook-pixel6-api34")
