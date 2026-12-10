package com.satish.fleet.rollout;

/**
 * The engine's answer to a check-in: what the terminal should do next.
 * {@code duplicate} marks a re-delivered check-in that changed nothing;
 * {@code rejected} marks a check-in that does not fit the device's current
 * state (e.g. DOWNLOAD_COMPLETE before any download) and was ignored.
 */
public record CheckInResponse(
        boolean duplicate,
        boolean rejected,
        Action action,
        UpdateState state,
        String targetVersion,
        long resumeOffsetBytes,
        long firmwareSizeBytes) {

    public enum Action { NONE, START_DOWNLOAD, APPLY, VERIFY, UPDATED_ACK, RETRY_LATER }

    static CheckInResponse of(Action action, UpdateState state, String targetVersion,
                              long resumeOffsetBytes, long firmwareSizeBytes) {
        return new CheckInResponse(false, false, action, state, targetVersion, resumeOffsetBytes, firmwareSizeBytes);
    }

    static CheckInResponse duplicate(UpdateState state, String targetVersion, long firmwareSizeBytes) {
        return new CheckInResponse(true, false, Action.NONE, state, targetVersion, 0, firmwareSizeBytes);
    }

    static CheckInResponse rejected(UpdateState state, String targetVersion, long firmwareSizeBytes) {
        return new CheckInResponse(false, true, Action.NONE, state, targetVersion, 0, firmwareSizeBytes);
    }
}
