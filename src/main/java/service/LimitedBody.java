package service;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;

/** A request whose body ends with an exception when it is too large. {@link Problems} answers 413 then. */
final class LimitedBody extends HttpServletRequestWrapper {

    static final int MAX_BYTES = 1024 * 1024;

    static final class TooLargeException extends IOException {
        TooLargeException() {
            super("the body has more than %d bytes".formatted(MAX_BYTES));
        }
    }

    LimitedBody(HttpServletRequest request) {
        super(request);
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        // Known before a byte of it is read.
        if (getContentLengthLong() > MAX_BYTES) {
            throw new TooLargeException();
        }
        return new Counted(super.getInputStream());
    }

    @Override
    public BufferedReader getReader() throws IOException {
        return new BufferedReader(new InputStreamReader(getInputStream(), Charset.forName(getCharacterEncoding())));
    }

    private static final class Counted extends ServletInputStream {

        private final ServletInputStream body;
        private long count;

        Counted(ServletInputStream body) {
            this.body = body;
        }

        @Override
        public int read() throws IOException {
            var next = body.read();
            add(next == -1 ? 0 : 1);
            return next;
        }

        @Override
        public int read(byte[] into, int offset, int length) throws IOException {
            var read = body.read(into, offset, length);
            add(Math.max(read, 0));
            return read;
        }

        private void add(int read) throws TooLargeException {
            count += read;
            if (count > MAX_BYTES) {
                throw new TooLargeException();
            }
        }

        @Override
        public boolean isFinished() {
            return body.isFinished();
        }

        @Override
        public boolean isReady() {
            return body.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            body.setReadListener(listener);
        }
    }
}
