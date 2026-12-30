package android.os;

/** Minimal Messenger that sends directly to the target Handler. */
public final class Messenger {
    private final Handler handler;

    public Messenger(Handler handler) {
        this.handler = handler;
    }

    public Messenger(IBinder binder) {
        if (!(binder instanceof HandlerBinder)) {
            throw new IllegalArgumentException("not a host Handler binder");
        }
        this.handler = ((HandlerBinder) binder).handler;
    }

    public void send(Message message) throws RemoteException {
        if (handler == null) {
            throw new RemoteException();
        }
        handler.dispatchMessage(message);
    }

    public IBinder getBinder() {
        return new HandlerBinder(handler);
    }

    private static final class HandlerBinder implements IBinder {
        final Handler handler;

        HandlerBinder(Handler handler) {
            this.handler = handler;
        }
    }
}
