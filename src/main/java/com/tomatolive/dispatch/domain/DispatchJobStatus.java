package com.tomatolive.dispatch.domain;

public enum DispatchJobStatus {
    QUEUED,
    OFFER_SENT,
    ASSIGNED,
    EXHAUSTED,
    CANCELLED,
    DEAD_LETTER
}
