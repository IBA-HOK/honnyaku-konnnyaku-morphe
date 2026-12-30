package android.os;

/** Minimal Message with the fields and factory overloads used by the service. */
public final class Message {
    public int what;
    public int arg1;
    public int arg2;
    public int sendingUid;
    public Messenger replyTo;
    private final Bundle data = new Bundle();

    private Message() {
    }

    public static Message obtain() {
        return new Message();
    }

    public static Message obtain(Messenger replyTo, int what, int arg1, int arg2) {
        Message message = new Message();
        message.replyTo = replyTo;
        message.what = what;
        message.arg1 = arg1;
        message.arg2 = arg2;
        return message;
    }

    public Bundle getData() {
        return data;
    }
}
