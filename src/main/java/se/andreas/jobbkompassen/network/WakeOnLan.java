package se.andreas.jobbkompassen.network;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.HexFormat;

public class WakeOnLan {

    private WakeOnLan() {}

    public static void wake(String macAddress, String broadcastAddress)
        throws IOException {

        String hex = macAddress.replace("-", "").replace(":", "");

        if (!hex.matches("[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException(
                    "Ogiltig MAC-adress: " + macAddress
            );
        }

        byte[] mac = HexFormat.of().parseHex(hex);

        byte[] packet = new byte[102];
        Arrays.fill(packet, 0, 6, (byte) 0xFF);

        for (int i = 0; i < 16; i++) {
            System.arraycopy(mac, 0, packet, 6 + i * mac.length, mac.length);
        }

        var destination = InetAddress.getByName(broadcastAddress);

        try (var socket = new DatagramSocket()) {
            socket.setBroadcast(true);

            socket.send(new DatagramPacket(
                    packet,
                    packet.length,
                    destination,
                    9
            ));
        }
    }
}
