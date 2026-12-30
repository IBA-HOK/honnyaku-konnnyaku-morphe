package jp.hkm.translator;

/**
 * Pure lane bookkeeping for {@link TranslationService}.
 *
 * <p>Draft and receive requests have independent generations. Submitting a
 * draft invalidates any queued or running receive <em>attempt</em>, but keeps
 * the receive request relevant and returns a ticket for rescheduling it after
 * the draft. The attempt is what makes a cancelled receive decode distinguishable
 * from the request it was serving: a partial result from the old attempt is not
 * current and must not be delivered.
 *
 * <p>Submitting a newer receive replaces only the older receive request. Lane
 * cancellation clears only the requested lane. All state transitions are
 * synchronized because requests arrive on the main thread while the single
 * worker thread starts, completes, and leaves lanes.
 */
final class TranslationLaneState {
    static final int LANE_NONE = -1;
    static final int LANE_DRAFT = 0;
    static final int LANE_RECEIVE = 1;

    /** Identifies one receive request and one attempt to run it. */
    static final class ReceiveTicket {
        final Object job;
        final int request;
        final int attempt;

        ReceiveTicket(Object job, int request, int attempt) {
            this.job = job;
            this.request = request;
            this.attempt = attempt;
        }
    }

    /** The result of submitting a draft, including any receive work to reschedule. */
    static final class DraftSubmission {
        final int request;
        final ReceiveTicket rescheduledReceive;

        DraftSubmission(int request, ReceiveTicket rescheduledReceive) {
            this.request = request;
            this.rescheduledReceive = rescheduledReceive;
        }
    }

    private int draftGeneration;
    private int receiveGeneration;
    private int receiveAttempt;
    private Object receiveJob;
    private int runningLane = LANE_NONE;

    /** Submits a draft, superseding older drafts and preempting any receive attempt. */
    synchronized DraftSubmission submitDraft() {
        draftGeneration++;
        ReceiveTicket rescheduled = null;
        if (receiveJob != null) {
            receiveAttempt++;
            rescheduled = new ReceiveTicket(receiveJob, receiveGeneration, receiveAttempt);
        }
        return new DraftSubmission(draftGeneration, rescheduled);
    }

    /** Submits a receive request, superseding only an older receive request. */
    synchronized ReceiveTicket submitReceive(Object job) {
        if (job == null) {
            throw new NullPointerException("job");
        }
        receiveJob = job;
        receiveAttempt++;
        return new ReceiveTicket(job, ++receiveGeneration, receiveAttempt);
    }

    /** Returns the currently relevant receive attempt, or null when there is none. */
    synchronized ReceiveTicket currentReceive() {
        if (receiveJob == null) {
            return null;
        }
        return new ReceiveTicket(receiveJob, receiveGeneration, receiveAttempt);
    }

    synchronized boolean isDraftCurrent(int request) {
        return draftGeneration == request;
    }

    synchronized boolean isReceiveCurrent(ReceiveTicket ticket) {
        return ticket != null && isReceiveCurrentLocked(ticket);
    }

    /** Marks the lane as running only when {@code request} is still current. */
    synchronized boolean beginDraftAttempt(int request) {
        if (draftGeneration != request) {
            return false;
        }
        runningLane = LANE_DRAFT;
        return true;
    }

    /** Marks the lane as running only when the receive attempt is still current. */
    synchronized boolean beginReceiveAttempt(ReceiveTicket ticket) {
        if (!isReceiveCurrentLocked(ticket)) {
            return false;
        }
        runningLane = LANE_RECEIVE;
        return true;
    }

    /**
     * Completes the receive request only if the attempt is still current.
     * Preempted or cancelled attempts must not clear the request or reply.
     */
    synchronized boolean completeReceive(ReceiveTicket ticket) {
        if (!isReceiveCurrentLocked(ticket)) {
            return false;
        }
        receiveJob = null;
        receiveAttempt++;
        return true;
    }

    synchronized void leaveLane(int lane) {
        if (runningLane == lane) {
            runningLane = LANE_NONE;
        }
    }

    synchronized int runningLane() {
        return runningLane;
    }

    /**
     * Runs {@code cancel} under the lane lock only while {@code lane} is
     * running. This prevents the worker from finishing that lane and starting
     * a request in another lane between the check and the engine cancellation.
     */
    synchronized void cancelIfRunning(int lane, Runnable cancel) {
        if (runningLane == lane) {
            cancel.run();
        }
    }

    /**
     * Cancels one lane. Returns true when that lane was running, so the caller
     * knows to interrupt the engine decode.
     */
    synchronized boolean cancelLane(int lane) {
        if (lane == LANE_RECEIVE) {
            receiveGeneration++;
            receiveAttempt++;
            receiveJob = null;
        } else {
            draftGeneration++;
        }
        return runningLane == lane;
    }

    /** Cancels both lanes and forgets the receive request. */
    synchronized void cancelAll() {
        draftGeneration++;
        receiveGeneration++;
        receiveAttempt++;
        receiveJob = null;
    }

    private boolean isReceiveCurrentLocked(ReceiveTicket ticket) {
        return ticket != null
            && receiveJob == ticket.job
            && receiveGeneration == ticket.request
            && receiveAttempt == ticket.attempt;
    }
}
