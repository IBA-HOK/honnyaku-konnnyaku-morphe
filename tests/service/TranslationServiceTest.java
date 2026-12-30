package jp.hkm.translator;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Host-side regression checks for the real {@link TranslationService}
 * scheduling and protocol paths. Android, preferences, the model and the
 * native engine are replaced by the stubs in this directory.
 */
public class TranslationServiceTest {
    private static final long WAIT_MS = 5000L;
    private static final int RECEIVE_ARG = 2;
    private static final int DRAFT_ARG = 1;

    public static void main(String[] args) throws Exception {
        explicitReplyUsesSuppliedPair();
        draftPreemptsReceiveWithoutPartialOutput();
        cancelReceiveLeavesDraftAlone();
        cancelDraftLeavesReceiveAlone();
        cancelAllStopsBothLanes();
        System.out.println("Translation service tests passed");
    }

    /** Extended mode=reply must use its explicit pair, not preferences. */
    private static void explicitReplyUsesSuppliedPair() throws Exception {
        Engine.reset();
        LanguageSettings.reset();
        HkmPrefs.reset();
        try (Fixture fixture = new Fixture()) {
            Engine.scriptNext(call ->
                "  " + call.text + "|" + call.source + ">" + call.target + "  ");

            fixture.translate(
                TranslationService.MODE_REPLY, 41, 7, "fr", "de", "Bonjour"
            );

            Message reply = fixture.sink.await(message -> message.arg1 == 41);
            assert reply.what == TranslationService.MESSAGE_OK;
            assert reply.arg2 == 7;
            assert text(reply).equals("Bonjour|fr>de");
            assert LanguageSettings.sourceReads == 0;
            assert LanguageSettings.targetReads == 0;

            List<Engine.Call> calls = Engine.calls();
            assert calls.size() == 1;
            assert calls.get(0).text.equals("Bonjour");
            assert calls.get(0).source.equals("fr");
            assert calls.get(0).target.equals("de");
        }
    }

    /**
     * A draft preempts the running receive decode. The partial result from the
     * cancelled attempt is discarded, the draft replies first, and the still
     * current receive request is rescheduled after it.
     */
    private static void draftPreemptsReceiveWithoutPartialOutput() throws Exception {
        Engine.reset();
        LanguageSettings.reset();
        HkmPrefs.reset();
        CountDownLatch receiveStarted = new CountDownLatch(1);
        Engine.scriptNext(call -> {
            receiveStarted.countDown();
            Engine.awaitStop(call, WAIT_MS);
            return "PARTIAL-" + call.text;
        });
        Engine.scriptNext(call -> "DRAFT-" + call.text);
        Engine.scriptNext(call -> "FULL-" + call.text);

        try (Fixture fixture = new Fixture()) {
            int receiveId = 101;
            int draftId = 201;
            fixture.translate(
                TranslationService.MODE_RECEIVE, receiveId, RECEIVE_ARG,
                "en", "ja", "incoming"
            );
            if (!receiveStarted.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                dump("receive decode did not start", fixture, Engine.calls());
                throw new AssertionError("receive decode did not start");
            }

            fixture.translate(
                TranslationService.MODE_REPLY, draftId, DRAFT_ARG,
                "fr", "de", "draft"
            );

            Message draft = fixture.sink.await(message -> message.arg1 == draftId);
            assert draft.what == TranslationService.MESSAGE_OK;
            assert text(draft).equals("DRAFT-draft");

            Message receive = fixture.sink.await(message -> message.arg1 == receiveId);
            assert receive.what == TranslationService.MESSAGE_OK;
            assert receive.arg2 == RECEIVE_ARG;
            assert text(receive).equals("FULL-incoming");
            assert fixture.sink.count(message -> message.arg1 == receiveId) == 1;

            List<Message> replies = fixture.sink.snapshot();
            int draftIndex = -1;
            int receiveIndex = -1;
            for (int i = 0; i < replies.size(); i++) {
                if (replies.get(i).arg1 == draftId) {
                    draftIndex = i;
                }
                if (replies.get(i).arg1 == receiveId) {
                    receiveIndex = i;
                }
            }
            assert draftIndex >= 0 && receiveIndex > draftIndex;

            List<Engine.Call> calls = Engine.calls();
            assert calls.size() == 3;
            assert calls.get(0).text.equals("incoming");
            assert calls.get(1).text.equals("draft");
            assert calls.get(1).source.equals("fr");
            assert calls.get(1).target.equals("de");
            assert calls.get(2).text.equals("incoming");
            assert calls.get(2).source.equals("en");
            assert calls.get(2).target.equals("ja");
            assert Engine.cancelCount() >= 1;
        }
    }

    /**
     * mode=receive cancellation must neither cancel the running draft nor let
     * the queued receive request run after the draft is released.
     */
    private static void cancelReceiveLeavesDraftAlone() throws Exception {
        Engine.reset();
        LanguageSettings.reset();
        HkmPrefs.reset();
        CountDownLatch draftStarted = new CountDownLatch(1);
        CountDownLatch releaseDraft = new CountDownLatch(1);
        Engine.scriptNext(call -> {
            draftStarted.countDown();
            if (!releaseDraft.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("draft was not released");
            }
            return "DRAFT-" + call.text;
        });

        try (Fixture fixture = new Fixture()) {
            int draftId = 301;
            int receiveId = 302;
            int probeId = 303;
            fixture.translate(
                TranslationService.MODE_REPLY, draftId, DRAFT_ARG,
                "fr", "de", "draft"
            );
            assert draftStarted.await(WAIT_MS, TimeUnit.MILLISECONDS);

            fixture.translate(
                TranslationService.MODE_RECEIVE, receiveId, RECEIVE_ARG,
                "en", "ja", "incoming"
            );
            fixture.cancel(TranslationService.MODE_RECEIVE);
            assert Engine.cancelCount() == 0;

            releaseDraft.countDown();
            Message draft = fixture.sink.await(message -> message.arg1 == draftId);
            assert draft.what == TranslationService.MESSAGE_OK;
            assert text(draft).equals("DRAFT-draft");

            // This probe is queued after the cancelled receive. Once it replies,
            // any receive work that was not removed would already have run.
            fixture.translate(
                TranslationService.MODE_REPLY, probeId, DRAFT_ARG,
                "en", "ja", "probe"
            );
            Message probe = fixture.sink.await(message -> message.arg1 == probeId);
            assert probe.what == TranslationService.MESSAGE_OK;
            assert text(probe).equals("probe|en>ja");
            assert fixture.sink.count(message -> message.arg1 == receiveId) == 0;

            List<Engine.Call> calls = Engine.calls();
            assert calls.size() == 2;
            assert calls.get(0).text.equals("draft");
            assert calls.get(1).text.equals("probe");
        }
    }

    /**
     * Draft cancellation (also via the mode=draft alias) must abort the draft
     * without cancelling the receive queued behind it.
     */
    private static void cancelDraftLeavesReceiveAlone() throws Exception {
        cancelDraftLeavesReceive(TranslationService.MODE_REPLY);
        cancelDraftLeavesReceive("draft");
    }

    private static void cancelDraftLeavesReceive(String cancelMode) throws Exception {
        Engine.reset();
        LanguageSettings.reset();
        HkmPrefs.reset();
        CountDownLatch draftStarted = new CountDownLatch(1);
        Engine.scriptNext(call -> {
            draftStarted.countDown();
            Engine.awaitStop(call, WAIT_MS);
            return "PARTIAL-" + call.text;
        });

        try (Fixture fixture = new Fixture()) {
            int draftId = 401;
            int receiveId = 402;
            fixture.translate(
                TranslationService.MODE_REPLY, draftId, DRAFT_ARG,
                "fr", "de", "draft"
            );
            assert draftStarted.await(WAIT_MS, TimeUnit.MILLISECONDS);
            fixture.translate(
                TranslationService.MODE_RECEIVE, receiveId, RECEIVE_ARG,
                "en", "ja", "incoming"
            );

            fixture.cancel(cancelMode);

            Message receive = fixture.sink.await(message -> message.arg1 == receiveId);
            assert receive.what == TranslationService.MESSAGE_OK;
            assert text(receive).equals("incoming|en>ja");
            assert fixture.sink.count(message -> message.arg1 == draftId) == 0;
            assert Engine.cancelCount() >= 1;

            List<Engine.Call> calls = Engine.calls();
            assert calls.size() == 2;
            assert calls.get(0).text.equals("draft");
            assert calls.get(1).text.equals("incoming");
        }
    }

    /** Cancelling without a mode stops both lanes and sends no replies. */
    private static void cancelAllStopsBothLanes() throws Exception {
        Engine.reset();
        LanguageSettings.reset();
        HkmPrefs.reset();
        CountDownLatch draftStarted = new CountDownLatch(1);
        Engine.scriptNext(call -> {
            draftStarted.countDown();
            Engine.awaitStop(call, WAIT_MS);
            return "PARTIAL-" + call.text;
        });

        try (Fixture fixture = new Fixture()) {
            int draftId = 501;
            int receiveId = 502;
            int probeId = 503;
            fixture.translate(
                TranslationService.MODE_REPLY, draftId, DRAFT_ARG,
                "fr", "de", "draft"
            );
            assert draftStarted.await(WAIT_MS, TimeUnit.MILLISECONDS);
            fixture.translate(
                TranslationService.MODE_RECEIVE, receiveId, RECEIVE_ARG,
                "en", "ja", "incoming"
            );

            fixture.cancel(null);

            // The probe proves the worker drained past both cancelled lanes.
            fixture.translate(
                TranslationService.MODE_REPLY, probeId, DRAFT_ARG,
                "en", "ja", "after"
            );
            Message probe = fixture.sink.await(message -> message.arg1 == probeId);
            assert probe.what == TranslationService.MESSAGE_OK;
            assert text(probe).equals("after|en>ja");
            assert fixture.sink.count(message -> message.arg1 == draftId) == 0;
            assert fixture.sink.count(message -> message.arg1 == receiveId) == 0;
            assert Engine.cancelCount() >= 1;

            List<Engine.Call> calls = Engine.calls();
            assert calls.size() == 2;
            assert calls.get(0).text.equals("draft");
            assert calls.get(1).text.equals("after");
        }
    }

    private static String text(Message message) {
        return message.getData().getString("text");
    }

    private static void dump(String label, Fixture fixture, List<Engine.Call> calls) {
        System.err.println(label + "; engine calls=" + calls.size()
            + ", replies=" + fixture.sink.snapshot().size());
        for (Engine.Call call : calls) {
            System.err.println("  call '" + call.text + "' "
                + call.source + ">" + call.target);
        }
        for (Message message : fixture.sink.snapshot()) {
            System.err.println("  reply what=" + message.what + " id=" + message.arg1
                + " arg2=" + message.arg2 + " text='" + text(message) + "'");
        }
    }

    /** One freshly created service, client inbox and binder under test. */
    private static final class Fixture implements AutoCloseable {
        final Sink sink = new Sink();
        final Messenger client;
        final TranslationService service;
        final Messenger server;

        Fixture() {
            service = new TranslationService();
            client = new Messenger(new Handler(Looper.getMainLooper(), sink::onMessage));
            service.onCreate();
            server = new Messenger(service.onBind(new Intent()));
        }

        void translate(
            String mode, int id, int arg2, String source, String target, String text
        ) throws Exception {
            Message message = Message.obtain(
                null, TranslationService.MESSAGE_TRANSLATE, id, arg2
            );
            message.sendingUid = android.os.Process.myUid();
            message.replyTo = client;
            message.getData().putString("text", text);
            message.getData().putString(TranslationService.EXTRA_MODE, mode);
            message.getData().putString(TranslationService.EXTRA_SOURCE, source);
            message.getData().putString(TranslationService.EXTRA_TARGET, target);
            server.send(message);
        }

        void cancel(String mode) throws Exception {
            Message message = Message.obtain(
                null, TranslationService.MESSAGE_CANCEL, 0, 0
            );
            message.sendingUid = android.os.Process.myUid();
            if (mode != null) {
                message.getData().putString(TranslationService.EXTRA_MODE, mode);
            }
            server.send(message);
        }

        @Override
        public void close() {
            service.onDestroy();
        }
    }

    /** Thread-safe collection of replies delivered to the client Messenger. */
    private static final class Sink {
        private final List<Message> messages = new ArrayList<>();
        private final Object lock = new Object();

        boolean onMessage(Message message) {
            synchronized (lock) {
                messages.add(message);
                lock.notifyAll();
            }
            return true;
        }

        Message await(Predicate<Message> match) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS);
            synchronized (lock) {
                while (true) {
                    for (Message message : messages) {
                        if (match.test(message)) {
                            return message;
                        }
                    }
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) {
                        throw new AssertionError("timed out waiting for a reply; got " + summary());
                    }
                    lock.wait(
                        remaining / 1_000_000L,
                        (int) (remaining % 1_000_000L)
                    );
                }
            }
        }

        int count(Predicate<Message> match) {
            synchronized (lock) {
                int count = 0;
                for (Message message : messages) {
                    if (match.test(message)) {
                        count++;
                    }
                }
                return count;
            }
        }

        List<Message> snapshot() {
            synchronized (lock) {
                return new ArrayList<>(messages);
            }
        }

        private String summary() {
            StringBuilder out = new StringBuilder("[");
            for (Message message : messages) {
                if (out.length() > 1) {
                    out.append(", ");
                }
                out.append(message.what)
                    .append(':')
                    .append(message.arg1)
                    .append('/')
                    .append(message.arg2)
                    .append(" '")
                    .append(message.getData().getString("text"))
                    .append("'");
            }
            return out.append(']').toString();
        }
    }
}
