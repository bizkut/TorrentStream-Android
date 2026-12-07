package com.github.se_bastiaan.torrentstream;

import org.libtorrent4j.AlertListener;
import org.libtorrent4j.alerts.Alert;
import org.libtorrent4j.alerts.AlertType;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

class TorrentInputStream extends FilterInputStream implements AlertListener {
    private Torrent torrent;
    private boolean stopped;
    private long location;
    // the piece the reader was last in, so the pieces after it are prioritised once per piece
    private int lastPiece = -1;

    TorrentInputStream(Torrent torrent, InputStream inputStream) {
        super(inputStream);

        this.torrent = torrent;
    }

    @Override
    protected void finalize() throws Throwable {
        synchronized (this) {
            stopped = true;
            notifyAll();
        }

        super.finalize();
    }

    private synchronized boolean waitForPiece(long offset) {
        int piece = torrent.pieceIndexOf(offset);
        if (piece != lastPiece) {
            lastPiece = piece;
            torrent.prioritizeFrom(offset);
        }

        while (!Thread.currentThread().isInterrupted() && !stopped) {
            try {
                if (torrent.hasBytes(offset)) {
                    return true;
                }

                // woken by piece alerts, and checking every second in case an alert was dropped
                wait(1000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        return false;
    }

    @Override
    public synchronized int read() throws IOException {
        if (!waitForPiece(location)) {
            return -1;
        }

        location++;

        return super.read();
    }

    @Override
    public synchronized int read(byte[] buffer, int offset, int length) throws IOException {
        if (length <= 0) {
            return super.read(buffer, offset, length);
        }
        int pieceLength = torrent.getTorrentHandle().torrentFile().pieceLength();

        // every piece the read spans, including the one holding its last byte
        long end = location + length - 1;
        for (long position = location; ; position += pieceLength) {
            if (!waitForPiece(Math.min(position, end))) {
                return -1;
            }
            if (position >= end) break;
        }

        int read = super.read(buffer, offset, length);
        if (read > 0) {
            location += read;
        }
        return read;
    }

    @Override
    public void close() throws IOException {
        synchronized (this) {
            stopped = true;
            notifyAll();
        }

        super.close();
    }

    @Override
    public synchronized long skip(long n) throws IOException {
        long skipped = super.skip(n);
        location += skipped;
        return skipped;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    private synchronized void pieceFinished() {
        notifyAll();
    }

    @Override
    public int[] types() {
        return new int[]{
                AlertType.PIECE_FINISHED.swig(),
                AlertType.TORRENT_CHECKED.swig(),
        };
    }

    @Override
    public void alert(Alert<?> alert) {
        switch (alert.type()) {
            case PIECE_FINISHED:
            // pieces found on disk count as downloaded too
            case TORRENT_CHECKED:
                pieceFinished();
                break;
            default:
                break;
        }
    }
}
