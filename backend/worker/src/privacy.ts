import type { PrivacySafeLogEvent, PrivacySafeLogger } from "./types.js";

const SENSITIVE_QUERY_KEYS =
  /([?&](?:text|q|query|api_key|token|access_token|focus\.point\.lat|focus\.point\.lon|lat|lon|X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token)=)[^&\s]+/gi;
const JWT_PATTERN = /\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g;
const AUTH_HEADER_PATTERN = /\b(Bearer|Stadia-Auth)\s+[A-Za-z0-9._~+/=-]{6,}/gi;
const COORD_PAIR_PATTERN =
  /\b-?(?:90(?:\.0+)?|[1-8]?\d\.\d{3,})\s*,\s*-?(?:180(?:\.0+)?|(?:1[0-7]\d|[1-9]?\d)\.\d{3,})\b/g;
const COORD_JSON_PATTERN =
  /("(?:lat|lon|latitude|longitude)"\s*:\s*)-?\d+(?:\.\d+)?/gi;

// Strips queries, coordinates, JWTs, API keys, and signatures before any diagnostic string is emitted.
export function redactSensitiveText(input: string): string {
  return input
    .replace(SENSITIVE_QUERY_KEYS, "$1[REDACTED]")
    .replace(JWT_PATTERN, "[REDACTED_JWT]")
    .replace(AUTH_HEADER_PATTERN, "$1 [REDACTED]")
    .replace(COORD_JSON_PATTERN, "$1[REDACTED_COORD]")
    .replace(COORD_PAIR_PATTERN, "[REDACTED_COORDS]");
}

export function sanitizeLogEvent(event: PrivacySafeLogEvent): PrivacySafeLogEvent {
  return {
    level: event.level,
    requestId: event.requestId,
    method: event.method,
    route: event.route,
    status: event.status,
    durationMs: Math.max(0, Math.round(event.durationMs)),
    ...(event.tier ? { tier: event.tier } : {}),
    ...(event.subjectHashPrefix
      ? { subjectHashPrefix: event.subjectHashPrefix.slice(0, 8) }
      : {}),
    ...(event.errorCode ? { errorCode: event.errorCode } : {}),
    ...(event.cached !== undefined ? { cached: event.cached } : {}),
    ...(event.note ? { note: redactSensitiveText(event.note) } : {}),
  };
}

export function createConsoleLogger(): PrivacySafeLogger {
  return {
    log(event: PrivacySafeLogEvent): void {
      const safe = sanitizeLogEvent(event);
      const serialized = JSON.stringify(safe);
      if (safe.level === "error") {
        console.error(serialized);
      } else if (safe.level === "warn") {
        console.warn(serialized);
      } else {
        console.log(serialized);
      }
    },
  };
}
