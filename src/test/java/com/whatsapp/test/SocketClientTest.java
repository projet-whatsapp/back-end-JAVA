
package com.whatsapp.test;

import java.io.*;
import java.net.Socket;

public class SocketClientTest {

    public static void main(String[] args) {

        try (
                Socket client1 = new Socket("localhost", 5000);
                Socket client2 = new Socket("localhost", 5000);

                BufferedReader input1 = new BufferedReader(
                        new InputStreamReader(client1.getInputStream())
                );

                PrintWriter output1 = new PrintWriter(
                        client1.getOutputStream(), true
                );

                BufferedReader input2 = new BufferedReader(
                        new InputStreamReader(client2.getInputStream())
                );

                PrintWriter output2 = new PrintWriter(
                        client2.getOutputStream(), true
                )
        ) {

            // Connexion des deux clients
            System.out.println("Client 1: " + input1.readLine());
            System.out.println("Client 2: " + input2.readLine());

            // Envoyer des messages simultanément
            output1.println("PING");
            output2.println("PING");

            // Lire les réponses
            System.out.println("Client 1: " + input1.readLine());
            System.out.println("Client 2: " + input2.readLine());

            // Déconnexion
            output1.println("QUIT");
            output2.println("QUIT");

            System.out.println("Client 1: " + input1.readLine());
            System.out.println("Client 2: " + input2.readLine());

        } catch (IOException e) {
            System.err.println("Test failed: " + e.getMessage());
        }
    }
}
