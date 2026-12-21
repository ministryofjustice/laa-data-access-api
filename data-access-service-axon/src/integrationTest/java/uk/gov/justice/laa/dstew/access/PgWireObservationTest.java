package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;

class PgWireObservationTest {
  @Test
  void countsFramesNotMessageLikeBytesInPayload() throws Exception {
    try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        var client =
            new PgWireObservation()
                .createSocket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        var peer = listener.accept()) {
      client.setSoTimeout(5000);
      var toServer = client.getOutputStream();
      var fromServer = client.getInputStream();
      var server = peer.getOutputStream();
      send(toServer, 0, 0, 0, 8, 0, 3, 0, 0);
      respond(server, fromServer, 'Z', 0, 0, 0, 5, 'I');
      PgWireObservation.start();
      send(toServer, 'P', 0, 0, 0, 8, 'S', 'Z', 'H', 'Q');
      send(toServer, 'S', 0, 0, 0, 4);
      respond(server, fromServer, 'D', 0, 0, 0, 8, 'Z', 'H', 'S', 'Q');
      respond(server, fromServer, 'Z', 0, 0, 0, 5, 'I');
      var counts = PgWireObservation.finish();
      assertThat(counts.sent()).isEqualTo(1);
      assertThat(counts.ready()).isEqualTo(1);
      assertThat(counts.flushes()).isZero();
      assertThat(counts.maxInFlight()).isEqualTo(1);
    }
  }

  @Test
  void detectsPipeliningAndFlushes() throws Exception {
    try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        var client =
            new PgWireObservation()
                .createSocket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        var peer = listener.accept()) {
      client.setSoTimeout(5000);
      var toServer = client.getOutputStream();
      send(toServer, 0, 0, 0, 8, 0, 3, 0, 0);
      PgWireObservation.start();
      send(toServer, 'S', 0, 0, 0, 4, 'H', 0, 0, 0, 4, 'S', 0, 0, 0, 4);
      var fromServer = client.getInputStream();
      var server = peer.getOutputStream();
      respond(server, fromServer, 'Z', 0, 0, 0, 5, 'I', 'Z', 0, 0, 0, 5, 'I');
      var counts = PgWireObservation.finish();
      assertThat(counts.sent()).isEqualTo(2);
      assertThat(counts.ready()).isEqualTo(2);
      assertThat(counts.flushes()).isEqualTo(1);
      assertThat(counts.maxInFlight()).isEqualTo(2);
    }
  }

  private static void send(OutputStream stream, int... bytes) throws Exception {
    for (int value : bytes) {
      stream.write(value);
    }
  }

  private static void respond(OutputStream server, InputStream client, int... bytes)
      throws Exception {
    send(server, bytes);
    for (int ignored : bytes) {
      assertThat(client.read()).isNotNegative();
    }
  }
}
