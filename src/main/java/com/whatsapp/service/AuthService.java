
package com.whatsapp.service;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.User;

public class AuthService {

    private UserDAO userDAO = new UserDAO();

    // Inscription d'un nouvel utilisateur
    public String register(User user) {

        // 1. Vérifier si l'utilisateur est null
        if (user == null) {
            return "Informations invalides !";
        }

        // 2. Vérifier les champs obligatoires
        if (user.getUsername() == null ||
                user.getFullName() == null ||
                user.getPhoneNumber() == null ||
                user.getPassword() == null) {

            return "Tous les champs sont obligatoires !";
        }

        // 3. Vérifier les champs vides
        if (user.getUsername().trim().isEmpty() ||
                user.getFullName().trim().isEmpty() ||
                user.getPhoneNumber().trim().isEmpty() ||
                user.getPassword().trim().isEmpty()) {

            return "Veuillez remplir tous les champs !";
        }

        // 4. Vérifier la longueur du mot de passe
        if (user.getPassword().length() < 8) {
            return "Le mot de passe doit contenir au moins 8 caractères !";
        }

        // 5. Préparer les informations
        user.setUsername(user.getUsername().trim());
        user.setFullName(user.getFullName().trim());
        user.setPhoneNumber(user.getPhoneNumber().trim());
        user.setOnline(false);

        // 6. Enregistrer l'utilisateur
        if (userDAO.addUser(user)) {
            return "Inscription réussie !";
        }

        return "Erreur : numéro déjà utilisé ou problème lors de l'inscription !";
    }
}
