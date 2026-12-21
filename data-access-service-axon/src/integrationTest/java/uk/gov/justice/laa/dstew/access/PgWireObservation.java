package uk.gov.justice.laa.dstew.access;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import javax.net.SocketFactory;

/** Counts PostgreSQL protocol exchanges on the disposable test connection, not TCP packets. */
public final class PgWireObservation extends SocketFactory {
  private static final ThreadLocal<Counts> ACTIVE = new ThreadLocal<>();

  static void start() {
    if (ACTIVE.get() != null) {
      throw new IllegalStateException("Wire observation already active");
    }
    ACTIVE.set(new Counts());
  }

  static Counts finish() {
    Counts counts = ACTIVE.get();
    ACTIVE.remove();
    if (counts == null) {
      throw new IllegalStateException("Wire observation was not active");
    }
    return counts;
  }

  static Counts snapshot() {
    Counts active = ACTIVE.get();
    if (active == null) {
      throw new IllegalStateException("Wire observation was not active");
    }
    Counts copy = new Counts();
    copy.sent = active.sent;
    copy.ready = active.ready;
    copy.flushes = active.flushes;
    copy.maxInFlight = active.maxInFlight;
    return copy;
  }

  static final class Counts {
    private int sent;
    private int ready;
    private int flushes;
    private int maxInFlight;

    int sent() {
      return sent;
    }

    int ready() {
      return ready;
    }

    int flushes() {
      return flushes;
    }

    int maxInFlight() {
      return maxInFlight;
    }
  }

  @Override
  public Socket createSocket() {
    return new WireSocket();
  }

  @Override
  public Socket createSocket(String host, int port) throws IOException {
    Socket socket = createSocket();
    socket.connect(new InetSocketAddress(host, port));
    return socket;
  }

  @Override
  public Socket createSocket(InetAddress host, int port) throws IOException {
    Socket socket = createSocket();
    socket.connect(new InetSocketAddress(host, port));
    return socket;
  }

  @Override
  public Socket createSocket(String host, int port, InetAddress local, int localPort)
      throws IOException {
    Socket socket = createSocket();
    socket.bind(new InetSocketAddress(local, localPort));
    socket.connect(new InetSocketAddress(host, port));
    return socket;
  }

  @Override
  public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort)
      throws IOException {
    Socket socket = createSocket();
    socket.bind(new InetSocketAddress(local, localPort));
    socket.connect(new InetSocketAddress(host, port));
    return socket;
  }

  private static final class WireSocket extends Socket {
    private int pending;
    private final FrameReader frontend = new FrameReader(true, this);
    private final FrameReader backend = new FrameReader(false, this);
    private InputStream input;
    private OutputStream output;

    void frame(boolean fromClient, int type) {
      Counts active = ACTIVE.get();
      if (fromClient && (type == 'S' || type == 'Q')) {
        pending++;
        if (active != null) {
          active.sent++;
          active.maxInFlight = Math.max(active.maxInFlight, pending);
        }
      } else if (fromClient && type == 'H') {
        if (active != null) {
          active.flushes++;
        }
      } else if (!fromClient && type == 'Z' && pending > 0) {
        pending--;
        if (active != null) {
          active.ready++;
        }
      }
    }

    @Override
    public InputStream getInputStream() throws IOException {
      if (input == null) {
        input =
            new FilterInputStream(super.getInputStream()) {
              @Override
              public int read() throws IOException {
                int value = in.read();
                if (value >= 0) {
                  backend.accept(value);
                }
                return value;
              }

              @Override
              public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = in.read(bytes, offset, length);
                for (int i = 0; i < count; i++) {
                  backend.accept(bytes[offset + i] & 0xff);
                }
                return count;
              }
            };
      }
      return input;
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      if (output == null) {
        output =
            new FilterOutputStream(super.getOutputStream()) {
              @Override
              public void write(int value) throws IOException {
                out.write(value);
                frontend.accept(value & 0xff);
              }

              @Override
              public void write(byte[] bytes, int offset, int length) throws IOException {
                out.write(bytes, offset, length);
                for (int i = 0; i < length; i++) {
                  frontend.accept(bytes[offset + i] & 0xff);
                }
              }
            };
      }
      return output;
    }
  }

  private static final class FrameReader {
    private final boolean fromClient;
    private final WireSocket socket;
    private boolean startup;
    private int type = -1;
    private int lengthBytes;
    private int length;
    private int remaining;

    FrameReader(boolean fromClient, WireSocket socket) {
      this.fromClient = fromClient;
      this.socket = socket;
      startup = fromClient;
    }

    void accept(int value) throws IOException {
      if (remaining > 0) {
        remaining--;
        if (remaining == 0) {
          complete();
        }
        return;
      }
      if (!startup && type == -1) {
        type = value;
        return;
      }
      length = (length << 8) | value;
      lengthBytes++;
      if (lengthBytes == 4) {
        if (length < 4 || length > 128 * 1024 * 1024) {
          throw new IOException("Unexpected PostgreSQL protocol frame length: " + length);
        }
        remaining = length - 4;
        if (remaining == 0) {
          complete();
        }
      }
    }

    private void complete() {
      if (!startup) {
        socket.frame(fromClient, type);
      }
      startup = false;
      type = -1;
      lengthBytes = 0;
      length = 0;
    }
  }
}
