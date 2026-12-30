package jp.hkm.translator;

/**
 * Pure checks for the lane priority and attempt invalidation used by
 * TranslationService. The Android Handler/engine integration is exercised on
 * device; these checks pin the scheduling rules that keep a draft in front of
 * a received translation without delivering a cancelled decode's partial text.
 */
public class TranslationLaneStateTest {
    public static void main(String[] args) {
        draftPreemptsAndReschedulesReceive();
        repeatedDraftsKeepOnlyLatestReceiveAttempt();
        receiveSupersessionLeavesDraftAlone();
        laneCancellationIsIndependent();
        cancelAllClearsBothLanes();
        completionIsAtomicAndAttemptScoped();
        runningLaneTracksEnteredAttempts();
        cancelCallbackOnlyRunsForRunningLane();
        System.out.println("Translation lane state tests passed");
    }

    private static void draftPreemptsAndReschedulesReceive() {
        TranslationLaneState lanes = new TranslationLaneState();
        Object job = new Object();
        TranslationLaneState.ReceiveTicket receive = lanes.submitReceive(job);
        assert lanes.isReceiveCurrent(receive);
        assert lanes.currentReceive().job == job;
        assert lanes.currentReceive().request == receive.request;
        assert lanes.currentReceive().attempt == receive.attempt;

        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        assert draft.request > 0;
        assert lanes.isDraftCurrent(draft.request);
        assert draft.rescheduledReceive != null;
        assert draft.rescheduledReceive.job == job;
        assert draft.rescheduledReceive.request == receive.request;
        assert draft.rescheduledReceive.attempt != receive.attempt;
        assert !lanes.isReceiveCurrent(receive);
        assert lanes.isReceiveCurrent(draft.rescheduledReceive);
        assert lanes.currentReceive().attempt == draft.rescheduledReceive.attempt;

        assert new TranslationLaneState().submitDraft().rescheduledReceive == null;
    }

    private static void repeatedDraftsKeepOnlyLatestReceiveAttempt() {
        TranslationLaneState lanes = new TranslationLaneState();
        Object job = new Object();
        TranslationLaneState.ReceiveTicket initial = lanes.submitReceive(job);
        TranslationLaneState.DraftSubmission first = lanes.submitDraft();
        TranslationLaneState.DraftSubmission second = lanes.submitDraft();

        assert !lanes.isReceiveCurrent(initial);
        assert !lanes.isReceiveCurrent(first.rescheduledReceive);
        assert lanes.isReceiveCurrent(second.rescheduledReceive);
        assert second.rescheduledReceive.job == job;
        assert !lanes.isDraftCurrent(first.request);
        assert lanes.isDraftCurrent(second.request);
        assert !lanes.completeReceive(first.rescheduledReceive);
        assert lanes.completeReceive(second.rescheduledReceive);
        assert lanes.currentReceive() == null;
    }

    private static void receiveSupersessionLeavesDraftAlone() {
        TranslationLaneState lanes = new TranslationLaneState();
        Object firstJob = new Object();
        Object secondJob = new Object();
        TranslationLaneState.ReceiveTicket first = lanes.submitReceive(firstJob);
        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        TranslationLaneState.ReceiveTicket rescheduled = draft.rescheduledReceive;
        TranslationLaneState.ReceiveTicket second = lanes.submitReceive(secondJob);

        assert lanes.isDraftCurrent(draft.request);
        assert !lanes.isReceiveCurrent(first);
        assert !lanes.isReceiveCurrent(rescheduled);
        assert lanes.isReceiveCurrent(second);
        assert second.job == secondJob;
        assert lanes.currentReceive().job == secondJob;
    }

    private static void laneCancellationIsIndependent() {
        TranslationLaneState lanes = new TranslationLaneState();
        lanes.submitReceive(new Object());
        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        assert !lanes.cancelLane(TranslationLaneState.LANE_DRAFT);
        assert !lanes.isDraftCurrent(draft.request);
        assert lanes.isReceiveCurrent(draft.rescheduledReceive);
        assert !lanes.cancelLane(TranslationLaneState.LANE_RECEIVE);
        assert !lanes.isReceiveCurrent(draft.rescheduledReceive);
        assert lanes.currentReceive() == null;

        TranslationLaneState other = new TranslationLaneState();
        other.submitReceive(new Object());
        TranslationLaneState.DraftSubmission otherDraft = other.submitDraft();
        assert !other.cancelLane(TranslationLaneState.LANE_RECEIVE);
        assert !other.isReceiveCurrent(otherDraft.rescheduledReceive);
        assert other.currentReceive() == null;
        assert other.isDraftCurrent(otherDraft.request);
        assert !other.cancelLane(TranslationLaneState.LANE_DRAFT);
        assert !other.isDraftCurrent(otherDraft.request);
    }

    private static void cancelAllClearsBothLanes() {
        TranslationLaneState lanes = new TranslationLaneState();
        TranslationLaneState.ReceiveTicket receive = lanes.submitReceive(new Object());
        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        lanes.cancelAll();

        assert !lanes.isDraftCurrent(draft.request);
        assert !lanes.isReceiveCurrent(draft.rescheduledReceive);
        assert lanes.currentReceive() == null;

        TranslationLaneState.ReceiveTicket fresh = lanes.submitReceive(new Object());
        assert lanes.isReceiveCurrent(fresh);
        assert !lanes.isReceiveCurrent(receive);
        int freshDraft = lanes.submitDraft().request;
        assert lanes.isDraftCurrent(freshDraft);
        assert !lanes.isDraftCurrent(draft.request);
    }

    private static void completionIsAtomicAndAttemptScoped() {
        TranslationLaneState lanes = new TranslationLaneState();
        Object job = new Object();
        TranslationLaneState.ReceiveTicket receive = lanes.submitReceive(job);
        assert lanes.completeReceive(receive);
        assert !lanes.isReceiveCurrent(receive);
        assert lanes.currentReceive() == null;
        assert !lanes.completeReceive(receive);

        TranslationLaneState.ReceiveTicket second = lanes.submitReceive(job);
        TranslationLaneState.DraftSubmission draft = lanes.submitDraft();
        assert !lanes.completeReceive(second);
        assert lanes.isReceiveCurrent(draft.rescheduledReceive);
        assert lanes.completeReceive(draft.rescheduledReceive);
        assert lanes.currentReceive() == null;

        TranslationLaneState.ReceiveTicket third = lanes.submitReceive(new Object());
        TranslationLaneState.ReceiveTicket fourth = lanes.submitReceive(new Object());
        assert !lanes.completeReceive(third);
        assert lanes.completeReceive(fourth);
    }

    private static void runningLaneTracksEnteredAttempts() {
        TranslationLaneState lanes = new TranslationLaneState();
        assert lanes.runningLane() == TranslationLaneState.LANE_NONE;
        TranslationLaneState.ReceiveTicket receive = lanes.submitReceive(new Object());
        assert lanes.runningLane() == TranslationLaneState.LANE_NONE;
        assert lanes.beginReceiveAttempt(receive);
        assert lanes.runningLane() == TranslationLaneState.LANE_RECEIVE;
        lanes.leaveLane(TranslationLaneState.LANE_DRAFT);
        assert lanes.runningLane() == TranslationLaneState.LANE_RECEIVE;
        lanes.leaveLane(TranslationLaneState.LANE_RECEIVE);
        assert lanes.runningLane() == TranslationLaneState.LANE_NONE;

        TranslationLaneState stale = new TranslationLaneState();
        TranslationLaneState.ReceiveTicket old = stale.submitReceive(new Object());
        TranslationLaneState.DraftSubmission draft = stale.submitDraft();
        assert !stale.beginReceiveAttempt(old);
        assert stale.runningLane() == TranslationLaneState.LANE_NONE;
        assert stale.beginReceiveAttempt(draft.rescheduledReceive);
        assert stale.runningLane() == TranslationLaneState.LANE_RECEIVE;
        assert stale.cancelLane(TranslationLaneState.LANE_RECEIVE);
        assert stale.runningLane() == TranslationLaneState.LANE_RECEIVE;
        stale.leaveLane(TranslationLaneState.LANE_RECEIVE);
        assert stale.runningLane() == TranslationLaneState.LANE_NONE;

        int first = stale.submitDraft().request;
        int second = stale.submitDraft().request;
        assert !stale.beginDraftAttempt(first);
        assert stale.beginDraftAttempt(second);
        assert stale.runningLane() == TranslationLaneState.LANE_DRAFT;
        assert stale.cancelLane(TranslationLaneState.LANE_DRAFT);
        stale.leaveLane(TranslationLaneState.LANE_DRAFT);
        assert stale.runningLane() == TranslationLaneState.LANE_NONE;
    }

    private static void cancelCallbackOnlyRunsForRunningLane() {
        TranslationLaneState lanes = new TranslationLaneState();
        int[] cancels = {0};
        lanes.cancelIfRunning(TranslationLaneState.LANE_RECEIVE, () -> cancels[0]++);
        assert cancels[0] == 0;

        TranslationLaneState.ReceiveTicket receive = lanes.submitReceive(new Object());
        assert lanes.beginReceiveAttempt(receive);
        lanes.cancelIfRunning(TranslationLaneState.LANE_DRAFT, () -> cancels[0]++);
        assert cancels[0] == 0;
        lanes.cancelIfRunning(TranslationLaneState.LANE_RECEIVE, () -> cancels[0]++);
        assert cancels[0] == 1;

        lanes.leaveLane(TranslationLaneState.LANE_RECEIVE);
        lanes.cancelIfRunning(TranslationLaneState.LANE_RECEIVE, () -> cancels[0]++);
        assert cancels[0] == 1;
    }
}
