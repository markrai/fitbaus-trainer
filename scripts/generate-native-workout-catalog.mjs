import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { resolve } from "node:path";
import { parseWorkoutTemplateDocument } from "../dist/workoutTemplate.js";
import { transformWorkoutData, getHrTargets } from "../dist/workoutData.js";
import { resolveWorkoutPrescription } from "../dist/workoutPrescription.js";

export const source = new URL("../data.json", import.meta.url);
export const destination = new URL("../equipment-bridges/proform-smart-power-10/native/workout-core/src/main/resources/fitbaus/workout/catalog-v1.tsv", import.meta.url);

export function generateNativeCatalog(raw) {
  const normalized = raw.replace(/\r\n/g, "\n");
  const document = parseWorkoutTemplateDocument(JSON.parse(normalized));
  const digest = createHash("sha256").update(normalized, "utf8").digest("hex");
  const rows = [["FITBAUS_NATIVE_CATALOG", 1, "legacy-hr-target-resolver", 1, digest]];
  const ids = new Set();
  for (const day of document.weekly_plan) {
    for (const workout of day.variants ?? [day]) {
      if (!workout.activities.includes("bike")) continue;
      if (day.variants && !workout.id) throw new Error("Bike variant must have a stable id");
      const id = day.variants ? day.day + ":" + workout.id : day.day;
      if (ids.has(id)) throw new Error("Duplicate native workout id: " + id);
      ids.add(id);
      const blocks = transformWorkoutData({ weekly_plan: [{ ...workout, day: day.day, variants: undefined }] }, 0)[day.day];
      if (!blocks || ![blocks.warm, blocks.sustain, blocks.cool].every(v => Number.isSafeInteger(v * 60) && v > 0)) {
        throw new Error("Unsupported workout blocks: " + id);
      }
      const prescription = resolveWorkoutPrescription({
        workoutSelector: day.day, blocks, hrTargets: getHrTargets()[day.day],
        resolvedAt: "2024-01-01T00:00:00.000Z",
      });
      if (prescription.schemaVersion !== 1 || prescription.resolver.id !== "legacy-hr-target-resolver" ||
          prescription.resolver.version !== 1) throw new Error("Unqualified resolver version");
      rows.push(["W", id, day.day, day.variants ? workout.id : "-", workout.type, workout.intent,
        blocks.warm * 60, blocks.sustain * 60, blocks.cool * 60]);
      for (const p of prescription.phases) {
        const target = p.expectedHeartRate;
        if (!p.intensityId || p.displayTargetHrBpm == null || !target ||
            !Number.isInteger(target.min) || !Number.isInteger(target.max) ||
            target.min < 0 || target.max > 250 || target.min > target.max ||
            p.source !== "legacy_fallback" || p.quality !== "unverified" ||
            p.explanationCode !== "legacy_target_hr_bpm") throw new Error("Unsupported target: " + id);
        rows.push(["P", p.phaseId, p.kind, p.intensityId, p.detailName ?? "-", p.intervalIndex ?? "-",
          p.activeStartSec ?? "-", p.activeEndSec ?? "-", p.displayTargetHrBpm, target.min, target.max]);
      }
    }
  }
  if (!ids.size) throw new Error("Empty native bike catalog");
  return rows.map(row => row.map(value => {
    const field = String(value);
    if (!field || /[\t\r\n]/.test(field)) throw new Error("Unsupported catalog field");
    return field;
  }).join("\t")).join("\n") + "\n";
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  writeFileSync(destination, generateNativeCatalog(readFileSync(source, "utf8")), "utf8");
}
