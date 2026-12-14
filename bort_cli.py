#!/usr/bin/env python3
# -*- coding: utf-8 -*
import abc
import argparse  # requires Python 3.2+
import datetime
import glob
import logging
import logging.handlers
import os
import platform
import re
import shlex
import shutil
import subprocess
import sys
from string import Template
from typing import Any, Callable, Dict, Iterable, List, Optional, Tuple, Union

LOG_FILE = "validate-sdk-integration.log"

logging.basicConfig(format="%(message)s", level=logging.INFO)


class _ColorFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:  # pyright: ignore[reportImplicitOverride]
        message = super().format(record)
        if record.levelno == logging.WARNING:
            return f"\033[33m{message}\033[0m"
        return message


if sys.stderr.isatty():
    for _handler in logging.getLogger().handlers:
        _handler.setFormatter(_ColorFormatter("%(message)s"))

DEFAULT_ENCODING = "utf-8"
PLACEHOLDER_BORT_AOSP_PATCH_VERSION = "manually_patched"
PLACEHOLDER_BORT_APP_ID = "vnd.myandroid.bortappid"
PLACEHOLDER_BORT_OTA_APP_ID = "vnd.myandroid.bort.otaappid"
PLACEHOLDER_FEATURE_NAME = "vnd.myandroid.bortfeaturename"
PLACEHOLDER_SYSTEM = "__SYSTEM_PATH__"
RELEASES = range(7, 17 + 1)
SCRIPT_DIR = os.path.dirname(os.path.realpath(__file__))
GRADLE_PROPERTIES = os.path.join(SCRIPT_DIR, "MemfaultPackages", "gradle.properties")
PYTHON_MIN_VERSION = (3, 6, 0)
USAGE_REPORTER_APPLICATION_ID = "com.memfault.usagereporter"
USAGE_REPORTER_APK_PATH = r"package:/(system|system_ext|system/system_ext)/priv-app/MemfaultUsageReporter/MemfaultUsageReporter.apk"
MEMFAULT_DUMPSTATE_RUNNER_DATA_PATH = "/data/misc/MemfaultBugReports/"
MEMFAULT_DUMPSTATE_RUNNER_PATH = f"/{PLACEHOLDER_SYSTEM}/bin/MemfaultDumpstateRunner"
MEMFAULT_INIT_RC_PATH = f"/{PLACEHOLDER_SYSTEM}/etc/init/memfault_init.rc"
MEMFAULT_DUMPSTER_PATH = f"/{PLACEHOLDER_SYSTEM}/bin/MemfaultDumpster"
MEMFAULT_DUMPSTER_DATA_PATH = "/data/system/MemfaultDumpster/"
MEMFAULT_DUMPSTER_RC_PATH = f"/{PLACEHOLDER_SYSTEM}/etc/init/memfault_dumpster.rc"
MEMFAULT_STRUCTURED_RC_PATH = f"/{PLACEHOLDER_SYSTEM}/etc/init/memfault_structured_logd.rc"
MEMFAULT_STRUCTURED_APPLICATION_ID = "com.memfault.structuredlogd"
BORT_APK_PATH = (
    r"package:/(system|system_ext|system/system_ext)/priv-app/MemfaultBort/MemfaultBort.apk"
)
BORT_OTA_APK_PATH = (
    r"package:/(system|system_ext|system/system_ext)/priv-app/MemfaultBortOta/MemfaultBortOta.apk"
)
SYSTEM_PLAT_CIL_PATH = "/system/etc/selinux/plat_sepolicy.cil"
SYSTEM_EXT_CIL_PATH = "/system_ext/etc/selinux/system_ext_sepolicy.cil"
CIL_PATHS = [SYSTEM_PLAT_CIL_PATH, SYSTEM_EXT_CIL_PATH]
SYSFS_SECONTEXTS = {
    "/sys/devices/platform/soc/7824900.sdhci/mmc_host/mmc": "sysfs_mmc",
    "/sys/class/thermal": "sysfs_thermal",
    "/sys/devices/virtual/thermal": "sysfs_thermal",
}
# Sysfs nodes MemfaultDumpster falls back to for flash wear when the Health HAL does not
# implement getStorageInfo. See MemfaultDumpster/storage.h.
FLASH_WEAR_FIXED_PATHS = [
    "/sys/bus/mmc/devices/mmc0:0001/life_time",
    "/sys/devices/soc/624000.ufshc/health",
]
UFS_HEALTH_DESCRIPTOR_GLOBS = [
    "/sys/devices/platform/*/health_descriptor/life_time_estimation_a",
    "/sys/devices/platform/*/*/health_descriptor/life_time_estimation_a",
    "/sys/devices/platform/*/*/*/health_descriptor/life_time_estimation_a",
]
# ro.hardware values of the goldfish (ranchu) and cuttlefish emulators, which have no flash to wear.
EMULATOR_HARDWARE = {"goldfish", "ranchu", "cutf_cvm"}
UFS_HEALTH_SECONTEXT = "u:object_r:memfault_sysfs_ufs_health:s0"
LOG_ENTRY_SEPARATOR = "============================================================"
BORT_DIAGNOSTICS_URI = "content://com.memfault.bort.diagnostics/query"
COLLECT_LOGS_TIMEOUT_S = 120
DOCS_INTEGRATION_GUIDE = "https://docs.memfault.com/docs/android/android-getting-started-guide"
DOCS_ADD_SDK_TO_BUILD = f"{DOCS_INTEGRATION_GUIDE}#add-the-sdk-components-to-your-build"
DOCS_PATCH_BORT = f"{DOCS_INTEGRATION_GUIDE}#patch-bort"
DOCS_ENABLE_SDK = f"{DOCS_INTEGRATION_GUIDE}#enable-the-sdk"
DOCS_ENABLE_OTA = (
    "https://docs.memfault.com/docs/android/android-ota-update-client#enable-ota-update-client"
)
HINT_PRODUCT_MK = (
    "Include vendor/memfault/bort/product.mk in your device makefile, then rebuild and reflash."
    f" See {DOCS_ADD_SDK_TO_BUILD}"
)
HINT_SEPOLICY = (
    "Include vendor/memfault/bort/BoardConfig.mk in your BoardConfig.mk so that Bort's SELinux"
    f" policy is built, then rebuild and reflash. See {DOCS_ADD_SDK_TO_BUILD}"
)
HINT_DATA_DIR = (
    "This directory is created at boot by Bort's init .rc files. Fix any missing file or SELinux"
    " errors above, then reboot."
)
HINT_APP_DATA_DIR = (
    "This directory is created when the app first runs. Fix any app install errors, then reboot."
)

# A fix suggestion for a failed check: either fixed text, or a function of the command output
# (None if the command failed) that returns the text, or None when there's nothing to suggest.
Hint = Union[str, Callable[[Optional[str]], Optional[str]]]


def shlex_join(cmd):
    """
    Backport of shlex.join (which would require Python 3.8+)
    """
    return " ".join(cmd)


def readable_dir_type(path):
    """
    Arg parser for directory paths
    """
    if os.path.isdir(path) and os.access(path, os.R_OK):
        return path

    raise argparse.ArgumentTypeError("Couldn't find/access directory %r" % path)


def executable_bin_type(path):
    """
    Arg parser for binary paths
    """
    if os.path.isfile(path) and os.access(path, os.X_OK):
        return path

    raise argparse.ArgumentTypeError("Couldn't find/access binary at %s" % path)


def shell_command_type(arg):
    """
    Argument type for shell commands
    """
    parts = shlex.split(arg)

    if not parts:
        raise argparse.ArgumentTypeError("%s is not a valid command" % arg)

    cmd = parts[0]
    if not shutil.which(cmd):
        raise argparse.ArgumentTypeError("Couldn't find executable %s" % cmd)

    return parts


def android_application_id_type(arg):
    """
    Argument type for Android Application ID
    """
    if not re.match(r"^([a-z][a-z0-9]+)(\.[a-z][a-z0-9]+)+$", arg, re.RegexFlag.IGNORECASE):
        raise argparse.ArgumentTypeError("Not a valid application ID: %r" % arg)

    return arg


def _replace_placeholders(content, mapping):
    for placeholder, value in mapping.items():
        content = content.replace(placeholder, value)

    return content


def _get_bort_version():
    properties = {}
    with open(GRADLE_PROPERTIES) as properties_file:
        for line in properties_file:
            matches = re.match(r"^([A-Z_]+)=(.*)\s+$", line)
            if matches:
                properties[matches.group(1)] = matches.group(2)
    return "%s.%s.%s" % (
        properties["UPSTREAM_MAJOR_VERSION"],
        properties["UPSTREAM_MINOR_VERSION"],
        properties["UPSTREAM_PATCH_VERSION"],
    )


class Command(abc.ABC):
    """
    Base class for commands
    """

    @abc.abstractmethod
    def run(self):
        pass


class PatchAOSPCommand(Command):
    """Apply Memfault's optional patches to the AOSP repository"""

    def __init__(
        self,
        aosp_root: str,
        check_patch_command,
        apply_patch_command,
        force: bool,
        android_release,
        patch_dir,
        exclude,
        include: List[str],
    ):
        self._aosp_root = aosp_root
        self._check_patch_command = check_patch_command or self._default_check_patch_command()
        self._apply_patch_command = apply_patch_command or self._default_apply_patch_command()
        self._force = force

        self._patches_dir = os.path.join(patch_dir, f"android-{android_release}")

        self._exclude_dirs = exclude or []
        self._include_dirs = include or []  # pyright: ignore[reportUnannotatedClassAttribute]
        self._errors = []
        self._warnings = []

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "patch-aosp")
        parser.add_argument(
            "aosp_root", type=readable_dir_type, help="The path of the checked out AOSP repository"
        )
        parser.add_argument(
            "--android-release",
            type=int,
            choices=RELEASES,
            required=True,
            help="Android platform version",
        )
        parser.add_argument(
            "--check-patch-command",
            type=shell_command_type,
            default=None,
            help="Command to check whether patch is applied. Expected to exit with status 0 if patch is applied.",
        )
        parser.add_argument(
            "--apply-patch-command",
            type=shell_command_type,
            default=None,
            help="Command to apply patch. The patch is provided through stdin.",
        )
        parser.add_argument(
            "--force",
            action="store_true",
            default=False,
            help="Apply patch, even when already applied.",
        )
        parser.add_argument(
            "--exclude", action="append", help="Directories to exclude from patching"
        )
        parser.add_argument(
            "--include", action="append", type=str, help="Directories to include in patching"
        )
        parser.add_argument(  # pyright: ignore[reportUnknownMemberType]
            "--patch-dir",
            type=str,
            default=os.path.join(SCRIPT_DIR, "patches"),
            help="Directory containing versioned patches to apply",
        )

    @staticmethod
    def _default_apply_patch_command():
        try:
            return shell_command_type("patch -f -p1")
        except argparse.ArgumentTypeError as error:
            sys.exit(str(error))

    @staticmethod
    def _default_check_patch_command():
        try:
            return shell_command_type("patch -R -p1 --dry-run")
        except argparse.ArgumentTypeError as error:
            sys.exit(str(error))

    def run(self):
        self._apply_all_patches()

        if self._errors:
            sys.exit("Some patches couldn't be applied.")

        if self._warnings:
            sys.exit("Some optional patches couldn't be applied.")

        logging.info("All patches applied successfully.")

    def _apply_all_patches(self):
        glob_pattern = os.path.join(self._patches_dir, "**", "git.diff")

        mapping = (
            {}
            if self._include_dirs == ["system/core/rootdir/etc"]
            else {PLACEHOLDER_BORT_AOSP_PATCH_VERSION: _get_bort_version()}
        )

        for patch_abspath in glob.iglob(glob_pattern, recursive=True):
            patch_relpath = os.path.relpath(patch_abspath, self._patches_dir)
            repo_subdir = os.path.dirname(patch_relpath)

            if repo_subdir in self._exclude_dirs:
                logging.info("Skipping patch: %r: excluded!", patch_relpath)
                continue

            if self._include_dirs and repo_subdir not in self._include_dirs:
                logging.info("Skipping patch: %r: not included!", patch_relpath)
                continue

            with open(patch_abspath) as patch_file:
                content = _replace_placeholders(patch_file.read(), mapping)

            if not self._force and self._check_patch(repo_subdir, patch_relpath, content):
                continue  # Already applied!

            self._apply_patch(repo_subdir, patch_relpath, content)

    def _check_patch(self, repo_subdir, patch_relpath, content) -> bool:
        check_cmd = self._check_patch_command
        try:
            subprocess.check_output(
                check_cmd,
                cwd=os.path.join(self._aosp_root, repo_subdir),
                input=content.encode(DEFAULT_ENCODING),
            )
        except (subprocess.CalledProcessError, FileNotFoundError):
            return False
        logging.info("Skipping patch %r: already applied!", patch_relpath)
        return True

    def _apply_patch(self, repo_subdir, patch_relpath, content):
        apply_cmd = self._apply_patch_command
        logging.info("Running %r (in %r)", shlex_join(apply_cmd), repo_subdir)

        try:
            output = subprocess.check_output(
                apply_cmd,
                cwd=os.path.join(self._aosp_root, repo_subdir),
                input=content.encode(DEFAULT_ENCODING),
                stderr=sys.stderr,
            )
            logging.info(output.decode(DEFAULT_ENCODING))

        except (subprocess.CalledProcessError, FileNotFoundError):
            if repo_subdir == "device/google/cuttlefish":
                logging.exception(
                    "Failed to apply %r (only needed for Cuttlefish/AVD)", patch_relpath
                )
                self._warnings.append(patch_relpath)
            else:
                logging.exception("Failed to apply %r", patch_relpath)
                self._errors.append(patch_relpath)


def _replace_placeholders_in_file(file_abspath, mapping):
    logging.info("Patching %r with %r", file_abspath, mapping)

    with open(file_abspath) as file:
        content = _replace_placeholders(file.read(), mapping)

    with open(file_abspath, "w") as file:
        file.write(content)


class PatchBortCommand(Command):
    """Configure Bort application IDs and feature names in the AOSP repository"""

    def __init__(self, path, bort_app_id, bort_ota_app_id=None, vendor_feature_name=None):
        self._path = path
        self._bort_app_id = bort_app_id
        self._bort_ota_app_id = bort_ota_app_id
        self._vendor_feature_name = vendor_feature_name or bort_app_id

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "patch-bort")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument("--bort-ota-app-id", type=android_application_id_type, required=False)
        parser.add_argument(
            "--vendor-feature-name", type=str, help="Defaults to the provided Application ID"
        )
        parser.add_argument(
            "path",
            type=readable_dir_type,
            help="The path to the MemfaultPackages folder from the SDK",
        )

    def run(self):
        for file_relpath in [
            "bort.properties",
        ]:
            replacements = {
                PLACEHOLDER_BORT_APP_ID: self._bort_app_id,
                PLACEHOLDER_FEATURE_NAME: self._vendor_feature_name,
            }

            if self._bort_ota_app_id:
                replacements[PLACEHOLDER_BORT_OTA_APP_ID] = self._bort_ota_app_id

            file_abspath = os.path.join(self._path, file_relpath)
            _replace_placeholders_in_file(
                file_abspath,
                mapping=replacements,
            )


def _get_shell_cmd_output_and_errors(
    *, description: str, cmd: Tuple
) -> Tuple[Optional[str], List[str]]:
    logging.info("\n%s", description)
    shell_cmd = shlex_join(cmd)
    logging.info("\t%s", shell_cmd)

    def _shell_command():
        try:
            return shell_command_type(shell_cmd)
        except argparse.ArgumentTypeError as arg_error:
            sys.exit(str(arg_error))

    try:
        # In case the host system is Windows, adb will used \r\n as line endings, and this breaks our regexes, so
        # configure universal newlines.
        output = subprocess.check_output(
            _shell_command(), stderr=sys.stderr, encoding="utf-8", universal_newlines=True
        )
    except subprocess.CalledProcessError as error:
        return None, [str(error)]
    result: str = output[:-1]  # Trim trailing newline
    return result, []


def _create_adb_command(cmd: Tuple, device: Optional[str] = None) -> Tuple:
    return ("adb", *(("-s", device) if device else ()), *cmd)


def _get_adb_shell_cmd_output_and_errors(
    *, description: str, cmd, device: Optional[str] = None
) -> Tuple[Optional[str], List[str]]:
    return _get_shell_cmd_output_and_errors(
        description=description, cmd=_create_adb_command(("shell", *cmd), device=device)
    )


def _query_provider(uri: str, device: Optional[str] = None) -> Tuple[Optional[str], List[str]]:
    return _get_shell_cmd_output_and_errors(
        description="contentprovider",
        cmd=_create_adb_command(("shell", "content", "query", "--uri", uri), device=device),
    )


def _query_jobscheduler(
    package: str, device: Optional[str] = None
) -> Tuple[Optional[str], List[str]]:
    return _get_shell_cmd_output_and_errors(
        description="jobscheduler",
        cmd=_create_adb_command(("shell", "dumpsys", "jobscheduler", package), device=device),
    )


class _Matcher(abc.ABC):
    @abc.abstractmethod
    def __call__(self, adb_output: str) -> Tuple[bool, str]:
        pass


class _RegexMatcher(_Matcher):
    def __init__(self, pattern: str) -> None:
        self._re = re.compile(pattern, flags=re.RegexFlag.MULTILINE)

    def __call__(self, adb_output: str) -> Tuple[bool, str]:
        return bool(self._re.search(adb_output)), f"Expected pattern: {self._re.pattern}"


class _IdleWhitelistMatcher(_Matcher):
    def __init__(self, bort_app_id: str) -> None:
        self._bort_app_id = bort_app_id

    def __call__(self, output: str) -> Tuple[bool, str]:
        lines = output.splitlines()
        for idx, line in enumerate(lines):
            if "Whitelist system apps:" in line:
                whitelist_start = idx
                break
        else:
            return False, "Failed to find 'Whitelist system apps' in output"
        for line in lines[whitelist_start:]:
            if self._bort_app_id in line:
                return True, f"Found '{self._bort_app_id}'"
        return False, f"Failed to find '{self._bort_app_id}' in 'Whitelist system apps' list"


class _ConnectedDeviceMatcher(_Matcher):
    def __init__(self, device: Optional[str]) -> None:
        self._device = device

    def __call__(self, output: str) -> Tuple[bool, str]:
        lines = output.splitlines()
        if len(lines) < 2:
            return False, "Too few output lines from 'adb devices'"
        if "List of devices attached" not in lines[0]:
            return False, "Unexpected output from 'adb devices'"
        # If a device was provided, verify it's connected
        if self._device:
            for line in lines[1:]:
                if self._device in line:
                    return True, f"Found '{self._device}'"
            return False, f"Failed to find '{self._device}'"

        # Otherwise, verify any device is connected
        # Entries look like 'XXX device'
        for line in lines[1:]:
            if "device" in line:
                return True, "Found a device"
        return False, "No connected devices"


class _AlwaysMatcher(_Matcher):
    def __call__(self, output: str) -> Tuple[bool, str]:
        return True, "OK"


def _format_error(description: str, *details: Any) -> str:  # noqa: ANN401
    return (2 * os.linesep).join(map(str, ("", description, *details)))


def _add_hint(errors: List[str], hint: Optional[Hint], output: Optional[str]) -> List[str]:
    text = hint(output) if callable(hint) else hint
    if not text:
        return errors
    return [f"{error}{2 * os.linesep}Fix: {text}" for error in errors]


def _expect_or_errors(
    *, output: Optional[str], description: str, matcher: _Matcher, hint: Optional[Hint] = None
) -> List[str]:
    if output is None:
        return _add_hint([_format_error(description, "No output to match")], hint, output)
    passed, reason = matcher(output)
    if not passed:
        logging.info("\t Test failed")
        return _add_hint(
            [_format_error(description, "Output did not match:", output, reason)], hint, output
        )

    logging.info("\tTest passed")
    return []


def _run_shell_cmd_and_expect(
    *, description: str, cmd: Tuple, matcher: _Matcher, hint: Optional[Hint] = None
) -> List[str]:
    output, errors = _get_shell_cmd_output_and_errors(description=description, cmd=cmd)
    if errors:
        return _add_hint(errors, hint, None)
    return _expect_or_errors(output=output, description=description, matcher=matcher, hint=hint)


def _run_adb_shell_cmd_and_expect(
    *,
    description: str,
    cmd: Tuple[str, ...],
    matcher: _Matcher,
    device: Optional[str] = None,
    hint: Optional[Hint] = None,
) -> List[str]:
    output, errors = _get_adb_shell_cmd_output_and_errors(
        description=description, cmd=cmd, device=device
    )
    if errors:
        return _add_hint(errors, hint, None)
    return _expect_or_errors(output=output, description=description, matcher=matcher, hint=hint)


def _run_adb_shell_dumpsys_package(
    package_id: str, device: Optional[str] = None
) -> Tuple[Optional[str], List[str]]:
    output, errors = _get_adb_shell_cmd_output_and_errors(
        description=f"Querying package info for {package_id}",
        cmd=("dumpsys", "package", package_id),
        device=device,
    )

    unable_to_find_str = f"Unable to find package: {package_id}"
    if output and unable_to_find_str in output:
        return None, [_format_error(unable_to_find_str, output)]

    return output, errors


def _check_file_ownership_and_secontext(
    *,
    path: str,
    mode: str,
    owner: str,
    group: str,
    secontext: str,
    missing_hint: str,
    device: Optional[str] = None,
    directory: bool = False,
) -> List[str]:
    def _hint(output: Optional[str]) -> Optional[str]:
        if not output or "No such file" in output:
            return missing_hint
        if secontext not in output:
            return HINT_SEPOLICY
        return None

    return _run_adb_shell_cmd_and_expect(
        description=f"Verifying {path} is installed correctly",
        cmd=("ls", "-lZd" if directory else "-lZ", path),
        matcher=_RegexMatcher(rf"^{mode}\s[0-9]+\s{owner}\s{group}\s{secontext}.*{path}$"),
        device=device,
        hint=_hint,
    )


def _log_errors(errors: Iterable[str]) -> None:
    for error in errors:
        logging.info(LOG_ENTRY_SEPARATOR)
        logging.info(error)


def _verify_device_connected(device: Optional[str] = None) -> List[str]:
    """
    If a target device is specified, verify that specific is connected. Otherwise, verify any device is connected.
    If there are multiple devices, `-s` (thus `--device`) must be used as well.
    """

    def _hint(output: Optional[str]) -> str:
        if output and "unauthorized" in output:
            return "Unlock the device, accept the USB debugging prompt, then run again."
        if output and "offline" in output:
            return "Reconnect the device or run `adb kill-server`, then run again."
        if device:
            return f"Connect '{device}', or pass the ID listed by `adb devices` as --device."
        return "Connect a device with USB debugging enabled and check that `adb devices` lists it."

    return _run_shell_cmd_and_expect(
        description="Verifying device is connected",
        cmd=("adb", "devices"),
        matcher=_ConnectedDeviceMatcher(device),
        hint=_hint,
    )


def _check_bort_app_id(bort_app_id: str) -> None:
    if bort_app_id == PLACEHOLDER_BORT_APP_ID:
        sys.exit(
            f"Invalid application ID '{bort_app_id}'. Please configure BORT_APPLICATION_ID in bort.properties."
        )


def _check_bort_ota_app_id(bort_ota_app_id: str) -> None:
    if bort_ota_app_id == PLACEHOLDER_BORT_OTA_APP_ID:
        sys.exit(
            f"Invalid application ID '{bort_ota_app_id}'. Please configure BORT_OTA_APPLICATION_ID in bort.properties."
        )


def _check_feature_name(feature_name: str) -> None:
    if feature_name == PLACEHOLDER_FEATURE_NAME:
        sys.exit(
            f"Invalid feature name '{feature_name}'. Please configure BORT_FEATURE_NAME in bort.properties."
        )


def _send_broadcast(
    bort_app_id: str, description: str, broadcast: Tuple, device: Optional[str] = None
):
    _check_bort_app_id(bort_app_id)
    output, errors = _get_adb_shell_cmd_output_and_errors(
        description=description, cmd=broadcast, device=device
    )
    logging.info(output)
    if errors:
        _log_errors(errors)
        sys.exit(" Failure: unable to send broadcast")
    logging.info("Sent broadcast: check logcat logs for result")


class RequestBugReport(Command):
    """Request an immediate bug report from a connected device"""

    def __init__(self, bort_app_id: str, device: Optional[str] = None):
        self._bort_app_id = bort_app_id
        self._device = device

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "request-bug-report")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.REQUEST_BUG_REPORT",
            "-n",
            f"{self._bort_app_id}/com.memfault.bort.receivers.ShellControlReceiver",
        )
        _send_broadcast(
            self._bort_app_id, "Requesting bug report from bort", broadcast_cmd, self._device
        )


class RequestMetricCollection(Command):
    """Request a metric collection from a connected device"""

    def __init__(self, bort_app_id: str, device: Optional[str] = None):
        self._bort_app_id = bort_app_id
        self._device = device

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "request-metrics")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.REQUEST_METRICS_COLLECTION",
            "-n",
            f"{self._bort_app_id}/com.memfault.bort.receivers.ShellControlReceiver",
        )
        _send_broadcast(
            self._bort_app_id, "Requesting metric collection from bort", broadcast_cmd, self._device
        )


class RequestUpdateConfig(Command):
    """Request the latest device configuration from a connected device"""

    def __init__(self, bort_app_id: str, device: Optional[str] = None):
        self._bort_app_id = bort_app_id
        self._device = device

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "request-update-config")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.REQUEST_UPDATE_CONFIGURATION",
            "-n",
            f"{self._bort_app_id}/com.memfault.bort.receivers.ShellControlReceiver",
        )
        _send_broadcast(
            self._bort_app_id,
            "Requesting bort to update configuration from Memfault",
            broadcast_cmd,
            self._device,
        )


class EnableBort(Command):
    """Enable Bort SDK operation from a connected device"""

    def __init__(self, bort_app_id, device=None):
        self._bort_app_id = bort_app_id
        self._device = device

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "enable-bort")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.BORT_ENABLE",
            "-n",
            f"{self._bort_app_id}/com.memfault.bort.receivers.ShellControlReceiver",
            "--ez",
            "com.memfault.intent.extra.BORT_ENABLED",
            "true",
        )
        _send_broadcast(self._bort_app_id, "Enabling bort", broadcast_cmd, self._device)


class OtaCheckForUpdates(Command):
    """Request an OTA update check from a connected device"""

    def __init__(self, bort_ota_app_id, device=None):
        self._bort_ota_app_id = bort_ota_app_id
        self._device = device

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "ota-check")
        parser.add_argument("--bort-ota-app-id", type=android_application_id_type, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_ota_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.OTA_CHECK_FOR_UPDATES_SHELL",
            "-n",
            f"{self._bort_ota_app_id}/com.memfault.bort.ota.lib.ShellCheckForUpdatesReceiver",
        )
        _send_broadcast(
            self._bort_ota_app_id, "Checking for OTA updates", broadcast_cmd, self._device
        )


class DevMode(Command):
    """Enable or disable developer mode from a connected device"""

    def __init__(self, bort_app_id, enabled, device=None):
        self._bort_app_id = bort_app_id
        self._device = device
        self._enabled = enabled

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "dev-mode")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument("--enabled", type=str, required=True)
        parser.add_argument(
            "--device",
            type=str,
            help="Optional device ID passed to ADB's `-s` flag. Required if multiple devices are connected.",
        )

    def run(self):
        _check_bort_app_id(self._bort_app_id)
        broadcast_cmd = (
            "am",
            "broadcast",
            "--receiver-include-background",
            "-a",
            "com.memfault.intent.action.DEV_MODE",
            "-n",
            f"{self._bort_app_id}/com.memfault.bort.receivers.ShellControlReceiver",
            "--ez",
            "com.memfault.intent.extra.DEV_MODE_ENABLED",
            f"{self._enabled}",
        )
        _send_broadcast(
            self._bort_app_id, "Changing Bort developer mode", broadcast_cmd, self._device
        )
        logging.info("")
        logging.info(
            "To bypass server-side rate limits temporarily for development, "
            "please enable Server-Side Development Mode for this device.\n"
            " - https://docs.memfault.com/docs/platform/rate-limiting/#server-side-development-mode"
        )


class ValidateConnectedDevice(Command):
    """Validate the SDK integration on a connected device"""

    def __init__(
        self,
        bort_app_id: str,
        bort_ota_app_id: Optional[str] = None,
        device: Optional[str] = None,
        vendor_feature_name: Optional[str] = None,
        ignore_enabled: bool = False,
        collect_logs: bool = False,
    ):
        self._bort_app_id = bort_app_id
        self._collect_logs: bool = collect_logs
        self._bort_ota_app_id = bort_ota_app_id
        self._device: Optional[str] = device
        self._vendor_feature_name = vendor_feature_name or bort_app_id
        self._errors: List[str] = []
        self._warnings: List[str] = []
        self._ignore_enabled = ignore_enabled
        sdk_version = self._query_sdk_version()
        if not sdk_version:
            _log_errors(_verify_device_connected(self._device))
            sys.exit(
                "Failure: could not get SDK version. Check that `adb devices` lists the device,"
                " and pass --device if more than one device is connected."
            )

        self.sdk_version = sdk_version
        if self.sdk_version >= 30:
            self.path_placeholders = {
                PLACEHOLDER_SYSTEM: "system_ext",
            }
        else:
            self.path_placeholders = {
                PLACEHOLDER_SYSTEM: "system",
            }

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "validate-sdk-integration")
        parser.add_argument("--bort-app-id", type=android_application_id_type, required=True)
        parser.add_argument("--bort-ota-app-id", type=android_application_id_type, required=False)
        parser.add_argument(
            "--device", type=str, help="Optional device ID passed to ADB's `-s` flag"
        )
        parser.add_argument(
            "--vendor-feature-name", type=str, help="Defaults to the provided Application ID"
        )
        parser.add_argument("--ignore-enabled", action="store_true")
        parser.add_argument(  # pyright: ignore[reportUnknownMemberType]
            "--collect-logs",
            action="store_true",
            help="Collect device logs and Bort diagnostics into a zip file to send to Memfault support",
        )

    def _getprop(self, key: str) -> Optional[str]:
        output, errors = _get_adb_shell_cmd_output_and_errors(
            description=f"Querying {key}", cmd=("getprop", key), device=self._device
        )
        if errors:
            self._errors.extend(errors)
        return output

    def _query_sdk_version(self) -> Optional[int]:
        version_str = self._getprop("ro.build.version.sdk")
        if version_str:
            return int(version_str)
        return None

    def _query_build_type(self) -> Optional[str]:
        return self._getprop("ro.build.type")

    def _check_sysfs_secontexts(self) -> List[str]:
        errors: List[str] = []
        for path, label in SYSFS_SECONTEXTS.items():
            description = f"Verifying {path} has {label} SELinux context"
            logging.info("\n%s", description)

            output, _ = _get_adb_shell_cmd_output_and_errors(
                description=description,
                cmd=("ls", "-lZd", path),
                device=self._device,
            )

            if not output:
                logging.info("\tSysfs path not found, skipping check")
                continue

            expected = f"u:object_r:{label}:s0"
            if not re.search(rf"\b{expected}\b", output):
                errors.append(
                    _format_error(
                        description,
                        f"Expected {expected} context, got: {output}",
                        "Please recheck selinux integration - see https://mflt.io/android-sepolicy.",
                    )
                )
            else:
                logging.info("\tTest passed")

        return errors

    def _bort_xml_hint(self) -> str:
        etc_dir = f"/{self.path_placeholders[PLACEHOLDER_SYSTEM]}/etc/permissions"
        return (
            f"Check that BORT_APPLICATION_ID in bort.properties is {self._bort_app_id} (the value"
            f" passed as --bort-app-id) and that com.memfault.bort.xml is installed in {etc_dir},"
            f" then rebuild and reflash. See {DOCS_PATCH_BORT}"
        )

    def _app_install_hint(self, app_name: str, app_id_hint: str, docs: str) -> Hint:
        def _hint(output: Optional[str]) -> str:
            if output and "package:/data/" in output:
                return (
                    f"{app_name} was installed with `adb install`, but it must be built into the"
                    f" system image as a privileged app. Uninstall it, then rebuild and reflash."
                    f" See {docs}"
                )
            return f"{app_name} is not installed. {app_id_hint}Rebuild and reflash. See {docs}"

        return _hint

    def _feature_hint(self, output: Optional[str]) -> str:
        if output and "feature:com.memfault.bort.privperms" in output:
            return (
                "Bort's permissions XML is installed, but with a different feature name. Pass the"
                " BORT_FEATURE_NAME value from bort.properties as --vendor-feature-name."
                f" See {DOCS_PATCH_BORT}"
            )
        return self._bort_xml_hint()

    def _warn(self, message: str) -> None:
        logging.warning("\tWARNING: %s", message)
        self._warnings.append(message)

    def _find_flash_wear_sysfs_problem(self) -> Optional[str]:
        """
        Returns None if MemfaultDumpster should be able to read a flash wear sysfs node, or a
        description of why it can't. Requires adb root.
        """
        output, _ = _get_adb_shell_cmd_output_and_errors(
            description="Looking for flash wear sysfs nodes",
            cmd=(
                "ls",
                "-Z",
                *FLASH_WEAR_FIXED_PATHS,
                *UFS_HEALTH_DESCRIPTOR_GLOBS,
                "2>/dev/null;",
                "true",
            ),
            device=self._device,
        )
        lines = [line.strip() for line in (output or "").splitlines() if line.strip()]

        if any(path in line for line in lines for path in FLASH_WEAR_FIXED_PATHS):
            return None

        ufs_lines = [line for line in lines if "/health_descriptor/" in line]
        if not ufs_lines:
            return "No eMMC or UFS health sysfs node found."

        if any(UFS_HEALTH_SECONTEXT in line for line in ufs_lines):
            return None

        return (
            f"Found a UFS health descriptor, but without the {UFS_HEALTH_SECONTEXT} SELinux"
            f" context so MemfaultDumpster cannot read it: {ufs_lines[0]}. Check that the image"
            f" includes the latest Bort sepolicy and that no vendor file_contexts or genfscon"
            f" entry overrides it - see https://mflt.io/android-sepolicy."
        )

    def _check_flash_wear_source(self, diagnostics: Dict[str, str], has_root: bool) -> None:
        logging.info("\nVerifying Bort has a flash wear (disk_wear.*) source")
        no_source = (
            "Bort has no flash wear source, so disk_wear.* metrics will not be reported. The"
            " Health HAL does not implement getStorageInfo and no sysfs fallback is readable."
        )
        if self._getprop("ro.hardware") in EMULATOR_HARDWARE:
            logging.info("\tSkipped: emulators have no flash storage")
            return

        source = diagnostics.get("flash_wear_source")

        if source is not None and source != "none":
            logging.info("\tTest passed (source: %s)", source)
            return

        if source is None:
            # Likely running the script against an older version of Bort, ignore.
            return

        problem = self._find_flash_wear_sysfs_problem() if has_root else None
        self._warn(f"{no_source} {problem}" if problem else no_source)

    def _check_sepolicy_cil(self):
        cmd_results = [
            _get_shell_cmd_output_and_errors(
                description="Verifying selinux access rules",
                cmd=_create_adb_command(("shell", "cat", cil_path), device=self._device),
            )
            for cil_path in CIL_PATHS
        ]

        found_dumpster_service = any(
            output
            and not errors
            and re.search(
                r"allow .*_app.* memfault_dumpster_service \(service_manager \(find\)\)", output
            )
            for (output, errors) in cmd_results
        )

        return (
            []
            if found_dumpster_service
            else [error for (_, errors) in cmd_results for error in errors]
            + [
                f"Expected a selinux rule (allow priv_app memfault_dumpster_service:service_manager find)"
                f" in one of {','.join(CIL_PATHS)}, please recheck integration - see https://mflt.io/android-sepolicy."
            ]
        )

    def _run_checks_requiring_root(self, sdk_version: int):
        _run_shell_cmd_and_expect(
            description="Restarting ADB with root permissions",
            cmd=_create_adb_command(("root",), device=self._device),
            matcher=_AlwaysMatcher(),
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=_replace_placeholders(MEMFAULT_DUMPSTATE_RUNNER_PATH, self.path_placeholders),
                missing_hint=HINT_PRODUCT_MK,
                mode="-rwxr-xr-x",
                owner="root",
                group="shell",
                secontext="u:object_r:dumpstate_exec:s0",
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=_replace_placeholders(MEMFAULT_INIT_RC_PATH, self.path_placeholders),
                missing_hint=HINT_PRODUCT_MK,
                mode="-rw-r--r--",
                owner="root",
                group="root",
                secontext="u:object_r:system_file:s0",
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=MEMFAULT_DUMPSTATE_RUNNER_DATA_PATH,
                missing_hint=HINT_DATA_DIR,
                mode="drwxrwxrwx",
                owner="system",
                group="system",
                secontext="u:object_r:memfault_bugreport_data_file:s0",
                directory=True,
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=_replace_placeholders(MEMFAULT_DUMPSTER_PATH, self.path_placeholders),
                missing_hint=HINT_PRODUCT_MK,
                mode="-rwxr-xr-x",
                owner="root",
                group="shell",
                secontext="u:object_r:dumpstate_exec:s0",
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=_replace_placeholders(MEMFAULT_DUMPSTER_RC_PATH, self.path_placeholders),
                missing_hint=HINT_PRODUCT_MK,
                mode="-rw-r--r--",
                owner="root",
                group="root",
                secontext="u:object_r:system_file:s0",
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=MEMFAULT_DUMPSTER_DATA_PATH,
                missing_hint=HINT_DATA_DIR,
                mode="drwx------",
                owner="root",
                group="root",
                secontext="u:object_r:memfault_dumpster_data_file:s0",
                directory=True,
                device=self._device,
            )
        )

        context = "privapp_data_file" if sdk_version >= 29 else "app_data_file"
        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=f"/data/data/{self._bort_app_id}/",
                missing_hint=HINT_APP_DATA_DIR,
                mode="drwx------",
                owner="u[0-9]+_a[0-9]+",
                group="u[0-9]+_a[0-9]+",
                secontext=f"u:object_r:{context}:s0",
                directory=True,
                device=self._device,
            )
        )

        if self._bort_ota_app_id:
            context = "privapp_data_file" if sdk_version >= 29 else "app_data_file"
            self._errors.extend(
                _check_file_ownership_and_secontext(
                    path=f"/data/data/{self._bort_ota_app_id}/",
                    missing_hint=HINT_APP_DATA_DIR,
                    mode="drwx------",
                    owner="u[0-9]+_a[0-9]+",
                    group="u[0-9]+_a[0-9]+",
                    secontext=f"u:object_r:{context}:s0",
                    directory=True,
                    device=self._device,
                )
            )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=_replace_placeholders(MEMFAULT_STRUCTURED_RC_PATH, self.path_placeholders),
                missing_hint=HINT_PRODUCT_MK,
                mode="-rw-r--r--",
                owner="root",
                group="root",
                secontext="u:object_r:system_file:s0",
                device=self._device,
            )
        )

        self._errors.extend(
            _check_file_ownership_and_secontext(
                path=f"/data/data/{MEMFAULT_STRUCTURED_APPLICATION_ID}/",
                missing_hint=HINT_APP_DATA_DIR,
                mode="drwx------",
                owner="system",
                group="system",
                secontext="u:object_r:system_app_data_file:s0",
                directory=True,
                device=self._device,
            )
        )

        self._errors.extend(self._check_sysfs_secontexts())

        if sdk_version >= 28:
            self._errors.extend(self._check_sepolicy_cil())

    def _check_bort_permissions(self, bort_package_info: Optional[str], sdk_version: int):
        missing: List[str] = []
        for permission, min_sdk_version in (
            ("android.permission.FOREGROUND_SERVICE", 28),
            ("android.permission.RECEIVE_BOOT_COMPLETED", 1),
            ("android.permission.INTERNET", 1),
            ("android.permission.ACCESS_NETWORK_STATE", 1),
            ("android.permission.DUMP", 1),
            ("android.permission.WAKE_LOCK", 1),
            ("android.permission.READ_LOGS", 1),
            ("android.permission.PACKAGE_USAGE_STATS", 1),
            ("android.permission.INTERACT_ACROSS_USERS", 1),
            ("android.permission.REAL_GET_TASKS", 21),
        ):
            if sdk_version < min_sdk_version:
                logging.info(
                    "\nSkipping check for '%s' because it is not supported (SDK version %d < %d)",
                    permission,
                    sdk_version,
                    min_sdk_version,
                )
                continue
            description = f"Verifying MemfaultBort app has permission '{permission}'"
            logging.info("\n%s", description)
            if bort_package_info is None:
                # Already reported as a missing package.
                logging.info("\t Test failed")
                continue
            if re.search(rf"{permission}: granted=true", bort_package_info):
                logging.info("\tTest passed")
            else:
                logging.info("\t Test failed")
                missing.append(permission)

        if missing:
            self._errors.append(
                _format_error(
                    "Verifying MemfaultBort app permissions",
                    "Permissions not granted: " + ", ".join(missing),
                    f"Fix: {self._bort_xml_hint()}",
                )
            )

    def _check_package_versions(self, *package_infos: Optional[str]):
        description = "\nVerifying Bort packages have the same version"
        logging.info(description)
        if not all(package_infos):
            logging.info("\t Test failed")
            self._errors.append(_format_error(description, "Missing package info"))
            return

        def _find_version_names(info: str):
            version_names = re.findall(r"versionName=(\S+)", info, re.RegexFlag.MULTILINE)
            if len(version_names) > 1:
                self._errors.append(
                    _format_error(description, "Multiple versions of same package found:", info)
                )
            return version_names[0]

        versions = {_find_version_names(info) for info in package_infos if info}
        if len(versions) > 1:
            self._errors.append(
                _format_error(
                    description,
                    "Different versions found:",
                    *package_infos,
                    "Fix: Bort and UsageReporter must come from the same Bort SDK release. Build"
                    " both from the same release, then rebuild and reflash.",
                )
            )

        logging.info("\tTest passed")

    def _query_bort_diagnostics(self) -> Tuple[Dict[str, str], List[str]]:
        output, errors = _query_provider(BORT_DIAGNOSTICS_URI, self._device)
        if not output:
            self._errors.append(
                _format_error(
                    "Error querying Bort diagnostics provider",
                    *errors,
                    "Fix: Bort is not installed, is crashing, or is too old to have the diagnostics"
                    " provider. Fix any app install errors and check logcat for Bort crashes.",
                )
            )
            return {}, []
        """
        Example output:
Row: 0 key=enabled, value=true
Row: 1 key=requires_runtime_enable, value=true
        """
        diagnostic_entries: Dict[str, str] = {}
        errors: List[str] = []
        for entry in re.findall(r"Row: \d+ key=(\S+), value=(.*)", output, re.RegexFlag.MULTILINE):
            key = entry[0]
            value = entry[1]
            if key == "bort_error":
                errors.append(value)
            else:
                diagnostic_entries[key] = value
        return diagnostic_entries, errors

    def _validate_bort_diagnostics(self) -> Dict[str, str]:
        diagnostics, errors = self._query_bort_diagnostics()
        logging.info("Bort Diagnostics:")
        for key, value in diagnostics.items():
            logging.info("   %s = %s", key, value)
        if not self._ignore_enabled:
            if diagnostics.get("enabled", None) != "true":
                device_arg = f" --device {self._device}" if self._device else ""
                self._errors.append(
                    "Bort is not enabled. Fix: enable it with `bort_cli.py enable-bort --bort-app-id"
                    f" {self._bort_app_id}{device_arg}` and run again, or pass --ignore-enabled to"
                    f" skip this check. See {DOCS_ENABLE_SDK}"
                )
        if len(errors) > 0:
            logging.warning("\nBort Errors:")
            for error in errors:
                logging.warning("   %s", error)
        failed_jobs = [
            key[len("job_latest_") :]
            for key, value in diagnostics.items()
            if key.startswith("job_latest_")
            and ("result=Failure" in value or "result=Error:" in value)
        ]
        if failed_jobs:
            self._warn(
                "The latest run of these Bort jobs failed: "
                + ", ".join(failed_jobs)
                + ". Check logcat for errors from Bort around the time they ran."
            )
        return diagnostics

    def _validate_jobs(self):
        output, errors = _query_jobscheduler(self._bort_app_id, self._device)
        if not output:
            self._errors.append(_format_error("Error querying Bort diagnostics provider", *errors))
            return

        # We can't identify jobs (there is no tag or ID which we can map to Bort), so just check for all unsatisfied
        # constraints.
        for line in output.splitlines():
            if line.strip().startswith("Unsatisfied constraints:"):
                logging.info(line)

    def _collect_device_logs(self) -> str:
        """
        Gather what Memfault support needs to diagnose a failed integration into a zip file.
        """
        timestamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")  # noqa: DTZ005
        out_dir = f"bort-validation-logs-{timestamp}"
        os.makedirs(out_dir)
        logging.info("\nCollecting device logs into %s", out_dir)

        def _adb_to_file(filename: str, *cmd: str) -> Optional[str]:
            full_cmd = ["adb", *(["-s", self._device] if self._device else []), *cmd]
            logging.info("\t%s > %s", shlex_join(full_cmd), filename)
            try:
                result = subprocess.run(
                    full_cmd,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    encoding="utf-8",
                    errors="replace",
                    timeout=COLLECT_LOGS_TIMEOUT_S,
                    check=False,
                )
            except (OSError, subprocess.TimeoutExpired) as error:
                logging.warning("\tWARNING: failed to collect %s: %s", filename, error)
                return None
            with open(os.path.join(out_dir, filename), "w", encoding=DEFAULT_ENCODING) as f:
                f.write(result.stdout)
            return result.stdout if result.returncode == 0 else None

        # Not available on user builds, which is fine: dmesg is then skipped and SELinux denials
        # come from logcat instead.
        _adb_to_file("adb_root.txt", "root")
        _adb_to_file("adb_wait_for_device.txt", "wait-for-device")

        _adb_to_file("diagnostics.txt", "shell", "content", "query", "--uri", BORT_DIAGNOSTICS_URI)
        _adb_to_file("getprop.txt", "shell", "getprop")
        logcat = _adb_to_file("logcat.txt", "logcat", "-d", "-b", "all", "-v", "threadtime")
        dmesg = _adb_to_file("dmesg.txt", "shell", "dmesg")
        _adb_to_file(
            "dumpsys_jobscheduler.txt", "shell", "dumpsys", "jobscheduler", self._bort_app_id
        )
        _adb_to_file("dumpsys_dropbox.txt", "shell", "dumpsys", "dropbox")
        _adb_to_file("pm_list_features.txt", "shell", "pm", "list", "features")
        for app_id in filter(
            None, (self._bort_app_id, USAGE_REPORTER_APPLICATION_ID, self._bort_ota_app_id)
        ):
            _adb_to_file(f"dumpsys_package_{app_id}.txt", "shell", "dumpsys", "package", app_id)
            _adb_to_file(f"appops_{app_id}.txt", "shell", "appops", "get", app_id)

        avc_lines = [
            line
            for output in (dmesg, logcat)
            for line in (output or "").splitlines()
            if "avc: denied" in line
        ]
        with open(os.path.join(out_dir, "avc.txt"), "w", encoding=DEFAULT_ENCODING) as f:
            f.write("\n".join(avc_lines))
        if avc_lines:
            self._warn(
                f"Found {len(avc_lines)} SELinux denials (see avc.txt in the collected logs). Denials naming"
                " Bort, UsageReporter or MemfaultDumpster point at a sepolicy integration problem"
                " - see https://mflt.io/android-sepolicy."
            )

        return out_dir

    def _archive_device_logs(self, out_dir: str) -> None:
        # Copy the validation log last, so that it includes the summary of errors and warnings.
        for handler in logging.getLogger("").handlers:
            handler.flush()
        if os.path.exists(LOG_FILE):
            shutil.copy(LOG_FILE, out_dir)

        archive = shutil.make_archive(out_dir, "zip", root_dir=out_dir)
        shutil.rmtree(out_dir)
        logging.info("\nLogs collected into %s", archive)
        logging.info("Please send this file to Memfault support.")

    def run(self):
        should_rollover = os.path.exists(LOG_FILE) and os.path.getsize(LOG_FILE) > 0
        fh = logging.handlers.RotatingFileHandler(LOG_FILE, backupCount=5)
        if should_rollover:
            fh.doRollover()
        fh.setLevel(logging.DEBUG)
        logging.getLogger("").addHandler(fh)

        _check_bort_app_id(self._bort_app_id)
        if self._bort_ota_app_id:
            _check_bort_ota_app_id(self._bort_ota_app_id)
        _check_feature_name(self._vendor_feature_name)
        logging.info(LOG_ENTRY_SEPARATOR)
        logging.info("validate-sdk-integration %s", datetime.datetime.now())  # noqa: DTZ005
        errors = _verify_device_connected(self._device)
        if errors:
            _log_errors(errors)
            sys.exit("Failure: device not found. No tests run.")

        build_type = self._query_build_type()
        has_root = build_type != "user"
        if not has_root:
            logging.info(
                "'%s' build detected. Skipping validation checks that require adb root!", build_type
            )
        else:
            self._run_checks_requiring_root(self.sdk_version)

        self._errors.extend(
            _run_adb_shell_cmd_and_expect(
                description="Verifying MemfaultUsageReporter app is installed",
                cmd=("pm", "path", USAGE_REPORTER_APPLICATION_ID),
                matcher=_RegexMatcher(USAGE_REPORTER_APK_PATH),
                device=self._device,
                hint=self._app_install_hint(
                    "MemfaultUsageReporter",
                    "Include vendor/memfault/bort/product.mk in your device makefile. ",
                    DOCS_ADD_SDK_TO_BUILD,
                ),
            )
        )
        self._errors.extend(
            _run_adb_shell_cmd_and_expect(
                description="Verifying MemfaultBort app is installed",
                cmd=("pm", "path", self._bort_app_id),
                matcher=_RegexMatcher(BORT_APK_PATH),
                device=self._device,
                hint=self._app_install_hint(
                    "MemfaultBort",
                    "Include vendor/memfault/bort/product.mk in your device makefile, and check"
                    " that --bort-app-id matches BORT_APPLICATION_ID in bort.properties. ",
                    DOCS_ADD_SDK_TO_BUILD,
                ),
            )
        )

        if self._bort_ota_app_id:
            self._errors.extend(
                _run_adb_shell_cmd_and_expect(
                    description="Verifying MemfaultBort OTA app is installed",
                    cmd=("pm", "path", self._bort_ota_app_id),
                    matcher=_RegexMatcher(BORT_OTA_APK_PATH),
                    device=self._device,
                    hint=self._app_install_hint(
                        "MemfaultBortOta",
                        "Set TARGET_USES_MFLT_OTA := 1 in your device makefile, and check that"
                        " --bort-ota-app-id matches BORT_OTA_APPLICATION_ID in bort.properties. ",
                        DOCS_ENABLE_OTA,
                    ),
                )
            )

        self._errors.extend(
            _run_adb_shell_cmd_and_expect(
                description=f"Verifying device has feature {self._vendor_feature_name}",
                cmd=("pm", "list", "features"),
                matcher=_RegexMatcher(rf"^feature\:{self._vendor_feature_name}$"),
                device=self._device,
                hint=self._feature_hint,
            )
        )

        def _get_package_info(app_id: str) -> Optional[str]:
            package_info, errors = _run_adb_shell_dumpsys_package(app_id, device=self._device)
            self._errors.extend(errors)
            return package_info

        bort_package_info, usage_reporter_package_info = map(
            _get_package_info, (self._bort_app_id, USAGE_REPORTER_APPLICATION_ID)
        )

        self._check_bort_permissions(bort_package_info, self.sdk_version)
        self._check_package_versions(bort_package_info, usage_reporter_package_info)

        self._errors.extend(
            _run_adb_shell_cmd_and_expect(
                description="Verifying MemfaultBort is on device idle whitelist",
                cmd=("dumpsys", "deviceidle"),
                matcher=_IdleWhitelistMatcher(self._bort_app_id),
                device=self._device,
                hint=self._bort_xml_hint(),
            )
        )

        diagnostics = self._validate_bort_diagnostics()
        self._check_flash_wear_source(diagnostics, has_root)
        self._validate_jobs()

        logs_dir = self._collect_device_logs() if self._collect_logs else None

        if self._warnings:
            logging.info("")
            for warning in self._warnings:
                logging.warning("WARNING: %s", warning)

        for error in self._errors:
            logging.info(LOG_ENTRY_SEPARATOR)
            logging.info(error)

        if not self._errors:
            logging.info("")
            logging.info("SUCCESS: Bort SDK on the connected device appears to be valid")
            logging.info("Results written to %s", LOG_FILE)

        if logs_dir:
            self._archive_device_logs(logs_dir)
        elif self._errors or self._warnings:
            logging.warning(
                "\nIf you need help resolving these problems, run this command again with"
                " --collect-logs and send the resulting zip file to Memfault support."
            )

        if self._errors:
            sys.exit(f" Failure: One or more errors detected. See {LOG_FILE} for details")


class GenerateKeystore(Command):
    """Generate a keystore for signing the Bort APKs in the AOSP repository"""

    KEYSTORE_PROPERTIES_TEMPLATE = Template(
        """keyAlias=release_key
keyPassword=$password
storeFile=$store_file
storePassword=$password"""
    )

    def __init__(self, path, keytool_path, ota_keystore, password):
        self._path = path
        self._keytool_path = keytool_path
        self._is_ota_keystore = ota_keystore
        self._keystore_name = "ota_keystore" if ota_keystore else "bort_keystore"
        self._bort_properties_key = (
            "BORT_OTA_KEYSTORE_PROPERTIES_PATH" if ota_keystore else "BORT_KEYSTORE_PROPERTIES_PATH"
        )
        self._password = password

    @classmethod
    def register(cls, create_parser):
        parser = create_parser(cls, "generate-keystore")

        parser.add_argument(
            "path",
            type=readable_dir_type,
            help="The path to the MemfaultPackages folder from the SDK",
        )

        parser.add_argument(
            "--keytool-path",
            type=executable_bin_type,
            help="Path to the Java Keytool binary, defaults to $JAVA_HOME/bin/keytool",
            default=f"{os.environ.get('JAVA_HOME', None)}/bin/keytool",
        )

        parser.add_argument(
            "--ota-keystore",
            help="Generates a keystore for the OTA application",
            action="store_true",
        )

        parser.add_argument(
            "--password",
            type=str,
            help="String to set as the password for the keystore and key",
            required=True,
        )

    def run(self):
        if os.path.exists(f"{self._path}/{self._keystore_name}.jks"):
            raise FileExistsError(
                f"Can't create {self._path}/{self._keystore_name}.jks as it already exists. Please delete it and rerun if you want to make a new keystore."
            )
        cmd = [
            self._keytool_path,
            "-genkeypair",
            "-alias",
            "release_key",
            "-keypass",
            self._password,
            "-keystore",
            f"{self._keystore_name}.jks",
            "-storepass",
            self._password,
            "-validity",
            "10000",
            "-keyalg",
            "rsa",
        ]
        subprocess.check_output(
            cmd,
            cwd=os.path.join(self._path),
            stderr=sys.stderr,
        )
        logging.info("Keystore generated at %s", f"{self._path}/{self._keystore_name}.jks")

        keystore_properties = self.KEYSTORE_PROPERTIES_TEMPLATE.substitute(
            password=self._password,
            store_file=f"{self._keystore_name}.jks",
        )
        keystore_properties_file = f"{self._path}/{self._keystore_name}.properties"
        with open(keystore_properties_file, "w") as properties_file:
            properties_file.write(keystore_properties)

        logging.info(
            "Updating %s/bort.properties key %s with %s",
            self._path,
            self._bort_properties_key,
            keystore_properties_file,
        )

        with open(f"{self._path}/bort.properties", "r+") as bort_prop_file:
            lines = bort_prop_file.readlines()
            for line_no, _ in enumerate(lines):
                if lines[line_no].startswith(self._bort_properties_key):
                    logging.info("replacing line %s: %s", line_no, lines[line_no])
                    lines[line_no] = (
                        f"{self._bort_properties_key}={self._keystore_name}.properties\n"
                    )
                    break
            bort_prop_file.seek(0)
            bort_prop_file.truncate()
            bort_prop_file.writelines(lines)


class CommandLineInterface:
    def __init__(self):
        self._root_parser = argparse.ArgumentParser(
            description="Prepares and validates an AOSP device for Memfault Bort."
        )
        subparsers = self._root_parser.add_subparsers()

        def create_parser(command, *args, **kwargs):
            parser = subparsers.add_parser(*args, **kwargs)
            parser.set_defaults(command=command)
            return parser

        PatchAOSPCommand.register(create_parser)
        PatchBortCommand.register(create_parser)
        ValidateConnectedDevice.register(create_parser)
        RequestBugReport.register(create_parser)
        EnableBort.register(create_parser)
        OtaCheckForUpdates.register(create_parser)
        RequestMetricCollection.register(create_parser)
        RequestUpdateConfig.register(create_parser)
        DevMode.register(create_parser)
        GenerateKeystore.register(create_parser)

    def run(self):
        if tuple(int(i) for i in platform.python_version_tuple()) < PYTHON_MIN_VERSION:
            logging.error(
                "Python %s+ required, found %r",
                ".".join(str(i) for i in PYTHON_MIN_VERSION),
                platform.python_version(),
            )
            sys.exit(1)

        args = vars(self._root_parser.parse_args())
        command = args.pop("command", None)

        if not command:
            self._root_parser.print_help()
            sys.exit(1)

        command(**args).run()


if __name__ == "__main__":
    CommandLineInterface().run()
