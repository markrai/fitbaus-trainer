import { createReadStream } from "node:fs";
import { createInterface } from "node:readline";
import { qualifyWorkoutResponseForPassiveFitness } from "../dist/fitnessRefinement.js";
import { parseWorkoutResponse } from "../dist/workoutResponse.js";
import { parsePersonalizedPrescriptionEvaluation } from "../dist/personalizedPrescription.js";
import { parsePersonalizedPrescriptionCharacterization } from "../dist/personalizedPrescriptionCharacterization.js";
import { buildPersonalizationHistoryDetail } from "../dist/personalizationStatus.js";

if (process.argv.length !== 3) {
  console.error("Usage: node scripts/audit-native-fitness-evidence.mjs <verified workouts.ndjson>");
  process.exit(2);
}

const result = {
  workouts: 0,
  unknownOwner: 0,
  malformed: 0,
  phonePolicyQualified: 0,
  phonePolicyRejected: 0,
  reasons: {},
  missingResponses: 0,
  invalidResponses: 0,
  envelopeMismatches: 0,
  e1Recorded: 0,
  e1Accepted: 0,
  e2Recorded: 0,
  e2Accepted: 0,
  e2Characterized: 0,
};

const count = (reason) => {
  result.reasons[reason] = (result.reasons[reason] ?? 0) + 1;
};
const owners = new Set();
for await (const line of createInterface({ input: createReadStream(process.argv[2], { encoding: "utf8" }), crlfDelay: Infinity })) {
  if (!line.trim()) continue;
  result.workouts++;
  let row;
  try {
    row = JSON.parse(line);
  } catch {
    result.malformed++;
    continue;
  }
  const summary = row?.summary;
  const owner = summary?.athlete_id;
  if (typeof owner !== "string" || !owner.trim()) {
    result.unknownOwner++;
    continue;
  }
  owners.add(owner);
  if (summary.external_session_id !== row.session_id) {
    result.phonePolicyRejected++;
    result.envelopeMismatches++;
    count("envelope_session_mismatch");
    continue;
  }
  if (summary.workout_response === undefined) result.missingResponses++;
  else if (!parseWorkoutResponse(summary.workout_response)) result.invalidResponses++;
  const shadow = parsePersonalizedPrescriptionEvaluation(summary.shadow_prescription_evaluation);
  const validShadow = shadow && shadow.athleteId === owner && shadow.workoutSelector === summary.day ? shadow : null;
  if (summary.shadow_prescription_evaluation !== undefined) result.e1Recorded++;
  if (validShadow) result.e1Accepted++;
  if (summary.shadow_prescription_characterization !== undefined) result.e2Recorded++;
  const e2 = validShadow && summary.workout_response !== undefined
    ? parsePersonalizedPrescriptionCharacterization(summary.shadow_prescription_characterization, validShadow, {
      athleteId: owner, sessionId: row.session_id, workoutSelector: summary.day,
      activity: summary.activity, workoutResponse: summary.workout_response,
    }) : null;
  if (e2) {
    result.e2Accepted++;
    if (buildPersonalizationHistoryDetail(e2)?.kind === "candidate") result.e2Characterized++;
  }
  const qualified = qualifyWorkoutResponseForPassiveFitness(summary, owner);
  if (qualified.qualified) result.phonePolicyQualified++;
  else {
    result.phonePolicyRejected++;
    for (const reason of qualified.rejectionReasons) count(reason);
  }
}
console.log(JSON.stringify({ ...result, distinctKnownOwners: owners.size,
  interpretation: "Phone policy only; not native machine provenance, linkage, raw sample consistency, or fitness promotion." }, null, 2));
if (result.malformed) process.exitCode = 1;
