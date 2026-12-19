
package com.whatsapp.test;

import com.whatsapp.model.User;
import com.whatsapp.service.AuthService;

public class TestRegistration {

    public static void main(String[] args) {

        // 1. Créer le service d'inscription
        AuthService authService = new AuthService();

        // 2. Créer un nouvel utilisateur
        User user = new User(
                "ikram123",
                "Autre Utilisateur",
                "0611111112",
                "password123"
        );
        // 3. Effectuer l'inscription
        String result = authService.register(user);

        // 4. Afficher le résultat
        System.out.println("Résultat : " + result);
    }
}
