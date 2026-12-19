
package com.whatsapp.test;

import com.whatsapp.service.AuthService;
import com.whatsapp.model.User;

import java.util.Scanner;

public class TestLogin {

    public static void main(String[] args) {

        Scanner sc = new Scanner(System.in);
        AuthService authService = new AuthService();

        System.out.println("===== WHATSAPP LOGIN =====");

        System.out.print("Numéro de téléphone : ");
        String phone = sc.nextLine();

        System.out.print("Mot de passe : ");
        String password = sc.nextLine();

        // LOGIN
        System.out.println(authService.login(phone, password));

        if (authService.isLoggedIn()) {

            User user = authService.getCurrentUser();

            System.out.println("Bienvenue " + user.getUsername());
            System.out.println("Statut en ligne : " + user.isOnline());

            // LOGOUT
            System.out.println("\n===== DECONNEXION =====");
            System.out.println(authService.logout());

            System.out.println("Utilisateur connecté : "
                    + authService.isLoggedIn());
        }

        sc.close();
    }
}
