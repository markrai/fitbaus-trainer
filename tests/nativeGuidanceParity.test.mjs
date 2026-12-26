import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { createMachineGuidanceState } from "../dist/machines/guidance.js";
import { getProFormSmartPower10Guidance, classifyWorkResistanceAdjustment } from "../dist/machines/proformSmartPower10.js";

const rows = readFileSync(new URL("../test-fixtures/native-workouts/guidance/v1/replay.tsv", import.meta.url), "utf8").trim().split(/\r?\n/).slice(1).map(row => row.split("\t"));
const num = value => value === "-" ? undefined : Number(value);
const samples = value => value === "-" ? [] : value.split(",").map(pair => {
  const [elapsedSeconds, bpm] = pair.split(":").map(Number);
  return { elapsedSeconds, bpm };
});
const field = value => value === undefined ? "-" : String(value);
function observation(o) {
  if (!o) return "-";
  if (o.deferred) return "deferred";
  return [o.representativeHeartRate, o.representativeSampleCount, o.representativeWindowSpanSeconds,
    o.heartRateAssessment, o.decision, o.constraint, o.decisionReason, o.resistanceBefore, o.resistanceAfter].join(":");
}
test("native baseline guidance replay exactly matches reference decisions and state", () => {
  let scenario;
  let state;
  for (const row of rows) {
    const [name, phaseId, phaseKind, elapsed, duration, intent, min, max, recent, completed, ...expected] = row;
    if (name !== scenario) {
      state = createMachineGuidanceState();
      scenario = name;
    }
    const short = completed === "-" ? undefined : completed.split(";");
    const result = getProFormSmartPower10Guidance({
      machineId: "proform-smart-power-10", activity: "bike", phaseId, phaseKind,
      phaseElapsedSeconds: Number(elapsed), phaseDurationSeconds: Number(duration), workoutElapsedSeconds: Number(elapsed),
      intent: intent === "-" ? undefined : intent, targetHeartRateMin: num(min), targetHeartRateMax: num(max),
      recentHeartRates: samples(recent), completedShortWork: short && {
        phaseId: short[0], phaseDurationSeconds: Number(short[1]), resistance: Number(short[2]),
        targetHeartRateMin: num(short[3]), targetHeartRateMax: num(short[4]), recentHeartRates: samples(short[5]),
      },
    }, state);
    state = result.state;
    const g = result.guidance;
    const actual = [g.resistance, g.cadenceRpm, g.estimatedWatts, g.action, state.nextWorkResistance,
      Number(state.shortIntervalEvaluated), Number(state.mediumIntervalEvaluated), state.lastEvaluationPhaseElapsedSeconds,
      state.currentEvaluationCooldownSeconds, state.lastWorkAdjustmentDirection,
      result.workPhaseStarted?.initialEvaluationWaitSeconds, observation(result.workEvaluation),
      observation(result.priorWorkEvaluation)].map(field);
    assert.deepEqual(actual, expected, name + "/" + phaseId + "/" + elapsed);
  }
});
test("reference floor classification never recommends below one", () => {
  const actual = classifyWorkResistanceAdjustment(173, 160, 170, 1);
  assert.equal(actual.resistanceAfter, 1);
  assert.equal(actual.constraint, "r1_floor");
});
