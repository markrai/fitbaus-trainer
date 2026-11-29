"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");

const ROOT = path.resolve(__dirname, "..");
const BRIDGE = path.join(ROOT, "equipment-bridges", "proform-smart-power-10", "native");
const WINDOWS = process.platform === "win32";
const SDK_PACKAGES = ["platform-tools", "platforms;android-34", "build-tools;34.0.0",
  "ndk;26.1.10909125", "cmake;3.22.1"];
const BRIDGE_TESTS = [":equipment-protocol:test", ":bridge-app:testReleaseUnitTest",
  ":equipment-usb-probe:testDebugUnitTest", ":arcade:testDebugUnitTest"];
const BRIDGE_VERSIONS = [":printFitbausVersion", ":bridge-app:printFitbausVersion",
  ":equipment-protocol:printFitbausVersion"];
const GUARD = "cannot be combined with bridgeIdentity=production";

function command(tool, args, cwd = ROOT, capture = false) {
  let executable = tool;
  let argv = args;
  if (WINDOWS && (tool === "npm" || tool === "./gradlew")) {
    if (args.some((arg) => !/^[A-Za-z0-9_:.=/\-]+$/.test(arg))) {
      throw new Error("Unexpected batch command argument");
    }
    executable = process.env.ComSpec || "cmd.exe";
    argv = ["/d", "/s", "/c", [tool === "npm" ? "npm.cmd" : "gradlew.bat", ...args].join(" ")];
  }
  return spawnSync(executable, argv, {
    cwd,
    env: process.env,
    stdio: capture ? ["ignore", "pipe", "pipe"] : "inherit",
    encoding: capture ? "utf8" : undefined,
    maxBuffer: 64 * 1024 * 1024,
    windowsHide: true,
  });
}

function requireSuccess(result, label) {
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(label + " failed (" + (result.signal || result.status) + ")");
  return result;
}

function run(tool, args, cwd = ROOT) {
  console.log("> " + tool + " " + args.join(" "));
  return requireSuccess(command(tool, args, cwd), tool + " " + args.join(" "));
}

function output(result) {
  return (result.stdout || "") + "\n" + (result.stderr || "");
}

function nodeVersionWarning(version, hosted) {
  const major = Number(version.replace(/^v/, "").split(".")[0]);
  if (!Number.isInteger(major) || major < 22) {
    throw new Error("FitBaus requires Node.js 22 or newer; found " + version + ".");
  }
  if (major !== 22) {
    if (hosted) throw new Error("GitHub CI requires Node.js 22; found " + version + ".");
    return "Local Node.js " + version + " differs from GitHub CI (22); running the same checks.";
  }
  return null;
}

function ensureNode(hosted) {
  const warning = nodeVersionWarning(process.version, hosted);
  console.log("Node.js " + process.version);
  if (warning) console.warn("WARNING: " + warning);
}

function configureBridge() {
  if (WINDOWS && !process.env.JAVA_HOME && process.env.ProgramFiles) {
    const parent = path.join(process.env.ProgramFiles, "Microsoft");
    if (fs.existsSync(parent)) {
      const homes = fs.readdirSync(parent).filter((name) => name.startsWith("jdk-21") &&
        fs.existsSync(path.join(parent, name, "bin", "java.exe"))).sort();
      if (homes.length) process.env.JAVA_HOME = path.join(parent, homes[homes.length - 1]);
    }
  }
  const java = process.env.JAVA_HOME
    ? path.join(process.env.JAVA_HOME, "bin", WINDOWS ? "java.exe" : "java")
    : "java";
  const version = requireSuccess(command(java, ["-version"], ROOT, true), "Java version");
  if (!/\bversion "21(?:[.+-]|")/.test(output(version))) {
    throw new Error("GitHub CI uses JDK 21. Set JAVA_HOME to a JDK 21 installation.\n" + output(version));
  }
  console.log(output(version).trim());

  let sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  if (!sdk && WINDOWS && process.env.LOCALAPPDATA) {
    sdk = path.join(process.env.LOCALAPPDATA, "Android", "Sdk");
  }
  if (!sdk) throw new Error("Set ANDROID_HOME to your Android SDK directory.");
  sdk = path.resolve(sdk);
  if (process.env.ANDROID_HOME && process.env.ANDROID_SDK_ROOT &&
      path.resolve(process.env.ANDROID_HOME) !== path.resolve(process.env.ANDROID_SDK_ROOT)) {
    throw new Error("ANDROID_HOME and ANDROID_SDK_ROOT disagree.");
  }
  const missing = SDK_PACKAGES.filter((pkg) => {
    const directory = path.join(sdk, ...pkg.split(";"));
    return !fs.existsSync(path.join(directory, "source.properties"));
  });
  if (missing.length) {
    throw new Error("Missing Android SDK packages in " + sdk + ":\n" +
      missing.join("\n") + "\nInstall using Android Studio SDK Manager or sdkmanager " +
      missing.map((pkg) => '"' + pkg + '"').join(" "));
  }
  process.env.ANDROID_HOME = sdk;
  process.env.ANDROID_SDK_ROOT = sdk;
  console.log("Android SDK: " + sdk);
  if (!WINDOWS) fs.accessSync(path.join(BRIDGE, "gradlew"), fs.constants.X_OK);
}

function snapshot() {
  const diff = (args) => requireSuccess(command("git", args, ROOT, true), "Git diff").stdout;
  return {
    unstaged: diff(["diff", "--binary", "--no-ext-diff", "--no-textconv"]),
    staged: diff(["diff", "--cached", "--binary", "--no-ext-diff", "--no-textconv"]),
  };
}

function verifyTree(before, hosted) {
  if (hosted) {
    run("git", ["diff", "--exit-code"]);
    return;
  }
  const after = snapshot();
  if (before.unstaged !== after.unstaged || before.staged !== after.staged) {
    run("git", ["status", "--short"]);
    throw new Error("Trainer checks changed tracked files. Review git diff and regenerate/commit the required output.");
  }
  console.log("Tracked changes unchanged from the start of local CI.");
}

function trainer(hosted, execute = run, readTree = snapshot, verify = verifyTree) {
  const before = hosted ? null : readTree();
  execute("npm", ["ci"]);
  execute("npm", ["run", "build"]);
  execute("npm", ["run", "check"]);
  execute("npm", ["run", "check:version"]);
  execute("npm", ["test"]);
  verify(before, hosted);
}

function gradle(args) {
  run("./gradlew", args, BRIDGE);
}

function rejectQualification(flag) {
  const args = [":bridge-app:help", "-PbridgeIdentity=production",
    "-PunlockQualification=" + flag, "--no-daemon"];
  console.log("> ./gradlew " + args.join(" ") + " (expected rejection)");
  const result = command("./gradlew", args, BRIDGE, true);
  const log = output(result);
  if (result.error || result.signal || result.status === null || result.status === 0 || !log.includes(GUARD)) {
    console.error(log);
    throw new Error("production+" + flag + " did not fail with the expected Gradle guard: " + GUARD);
  }
  console.log("production+" + flag + " rejected with expected guard");
}

function bridge(executeGradle = gradle, execute = run, reject = rejectQualification) {
  executeGradle([...BRIDGE_TESTS, "--no-daemon", "--stacktrace"]);
  executeGradle([...BRIDGE_VERSIONS, "--no-daemon", "--stacktrace"]);
  execute(process.execPath, ["scripts/check-version-consistency.cjs", "--require-gradle=bridge"]);
  executeGradle([":bridge-app:help", "-PbridgeIdentity=staging", "-PunlockQualification=off", "--no-daemon"]);
  reject("auth");
  reject("lockout");
}

function parseArgs(args) {
  if (args.length > 2 || args.some((arg) => !["all", "trainer", "bridge", "--github"].includes(arg))) {
    throw new Error("Usage: ci [all|trainer|bridge]");
  }
  const modes = args.filter((arg) => arg !== "--github");
  if (modes.length > 1 || args.filter((arg) => arg === "--github").length > 1) {
    throw new Error("Usage: ci [all|trainer|bridge]");
  }
  return { mode: modes[0] || "all", hosted: args.includes("--github") };
}

function main(args) {
  const { mode, hosted } = parseArgs(args);
  ensureNode(hosted);
  const results = [];
  function job(name, work) {
    console.log("\n=== " + name + " ===");
    try {
      work();
      results.push([name, true]);
    } catch (error) {
      console.error(error.message);
      results.push([name, false]);
    }
  }
  if (mode !== "bridge") job("Trainer", () => trainer(hosted));
  if (mode !== "trainer") job("Native Bike Bridge", () => {
    configureBridge();
    bridge();
  });
  console.log("\n=== LOCAL CI SUMMARY ===");
  for (const [name, ok] of results) console.log((ok ? "PASS  " : "FAIL  ") + name);
  const passed = results.every(([, ok]) => ok);
  console.log(passed ? "CI PASSED" : "CI FAILED");
  return passed ? 0 : 1;
}

if (require.main === module) {
  try {
    process.exitCode = main(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}

module.exports = { trainer, bridge, parseArgs, nodeVersionWarning };
