export class AppError extends Error {
  constructor(code, message, status = 500, retryable = false) {
    super(message);
    this.name = "AppError";
    this.code = code;
    this.status = status;
    this.retryable = retryable;
  }
}

export function errorResponse(error) {
  const safe = error instanceof AppError
    ? error
    : new AppError("PROVIDER_FAILURE", "A provider failed while resolving the stream", 502, true);

  return {
    status: safe.status,
    body: {
      error: {
        code: safe.code,
        message: safe.message,
        retryable: safe.retryable,
      },
    },
  };
}
