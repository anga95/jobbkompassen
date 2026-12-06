package se.andreas.jobbkompassen.network;

public class WakeTest {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("Användning: WakeTest <mac-adress> <broadcast-adress>");
            return;
        }
        WakeOnLan.wake(args[0], args[1]);
        System.out.println("Väckningspaket skickat.");
    }
}
