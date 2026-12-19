
package com.whatsapp.test;

import com.whatsapp.client.ClientSocket;

import java.util.Scanner;

public class TestSocketLogin {

    public static void main(String[] args) {

        Scanner scanner = new Scanner(System.in);
        ClientSocket client = new ClientSocket();

        System.out.println("===== WHATSAPP SOCKET LOGIN =====");

        // Connexion au serveur
        if (!client.connect()) {
            System.out.println("Impossible de contacter le serveur !");
            scanner.close();
            return;
        }

        // Saisie des identifiants
        System.out.print("Numéro de téléphone : ");
        String phone = scanner.nextLine();

        System.out.print("Mot de passe : ");
        String password = scanner.nextLine();

        // Authentification via Socket
        boolean success = client.login(phone, password);

        if (success) {
            System.out.println("Bienvenue sur WhatsApp !");
        } else {
            System.out.println("Échec de la connexion !");
        }

        // Déconnexion
        client.disconnect();

        scanner.close();
    }
}
