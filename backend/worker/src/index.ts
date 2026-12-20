import { createWorkerHandler } from "./worker.js";

export default createWorkerHandler();
export { createWorkerHandler } from "./worker.js";
export type {
  AttestationResult,
  AttestationVerifier,
  AuthContext,
  CatalogDocument,
  CatalogRegion,
  Env,
  PlayBillingVerifier,
  PlayPurchaseInput,
  PrivacySafeLogEvent,
  PrivacySafeLogger,
  PurchaseVerificationResult,
  RadrTier,
  WorkerDependencies,
} from "./types.js";
