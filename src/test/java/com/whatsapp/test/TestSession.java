
package com.whatsapp.test;

import com.whatsapp.service.AuthService;
import com.whatsapp.model.User;

import java.util.Scanner;

public class TestSession {

    public static void main(String[] args) {

        Scanner sc = new Scanner(System.in);
        AuthService authService = new AuthService();

        System.out.println("===== TEST GESTION SESSION =====");

        System.out.print("Numéro de téléphone : ");
        String phone = sc.nextLine();

        System.out.print("Mot de passe : ");
        String password = sc.nextLine();

        // 1. Connexion
        System.out.println("\n===== CONNEXION =====");
        System.out.println(authService.login(phone, password));

        // 2. Vérifier la session
        if (authService.isLoggedIn()) {

            User user = authService.getCurrentUser();

            System.out.println("\n===== UTILISATEUR CONNECTÉ =====");
            System.out.println("ID : " + user.getId());
            System.out.println("Nom : " + user.getFullName());
            System.out.println("Téléphone : " + user.getPhoneNumber());
            System.out.println("Statut : " + user.isOnline());

            System.out.println("\nSession active : " + authService.isLoggedIn());

            // 3. Déconnexion
            System.out.println("\n===== DÉCONNEXION =====");
            System.out.println(authService.logout());

            // 4. Vérifier la session après déconnexion
            System.out.println("\n===== APRÈS DÉCONNEXION =====");
            System.out.println("Session active : " + authService.isLoggedIn());
            System.out.println("Utilisateur connecté : " + authService.getCurrentUser());

        } else {
            System.out.println("Aucune session active !");
        }

        sc.close();
    }
}
