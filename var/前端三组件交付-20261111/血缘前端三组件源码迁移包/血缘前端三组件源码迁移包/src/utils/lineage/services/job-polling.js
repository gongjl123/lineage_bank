const jobPollIntervalMillis = 7500;

export function waitForNextJobPoll() {
  return new Promise((resolve) => setTimeout(resolve, jobPollIntervalMillis));
}
