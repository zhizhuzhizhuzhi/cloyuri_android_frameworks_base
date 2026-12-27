// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import android.os.IBinder;
import android.os.RemoteException;

/**
 * Links a single foreground peripheral session to its owner. Callbacks only enqueue
 * changes on the USB handler. Serialize the enqueue with expiry and replacement.
 */
final class UsbPeripheralSession {
    private Owner mOwner;

    private final class Owner implements IBinder.DeathRecipient {
        final IBinder token;
        final Runnable disconnect;

        Owner(IBinder token, Runnable disconnect) {
            this.token = token;
            this.disconnect = disconnect;
        }

        @Override
        public void binderDied() {
            synchronized (UsbPeripheralSession.this) {
                if (mOwner != this) return;
                mOwner = null;
                disconnect.run();
            }
        }
    }

    synchronized boolean start(IBinder token, Runnable connect, Runnable disconnect) {
        if (mOwner != null) return false;
        Owner owner = new Owner(token, disconnect);
        try {
            token.linkToDeath(owner, 0);
        } catch (RemoteException alreadyDead) {
            return false;
        }
        mOwner = owner;
        try {
            connect.run();
            return true;
        } catch (RuntimeException failure) {
            unlink();
            throw failure;
        }
    }

    synchronized boolean finish(IBinder token) {
        if (mOwner == null || mOwner.token != token) return false;
        Owner previous = mOwner;
        unlink();
        previous.disconnect.run();
        return true;
    }

    synchronized void replaceWith(Runnable normalFunction) {
        unlink();
        normalFunction.run();
    }

    private void unlink() {
        if (mOwner == null) return;
        Owner previous = mOwner;
        mOwner = null;
        previous.token.unlinkToDeath(previous, 0);
    }
}
