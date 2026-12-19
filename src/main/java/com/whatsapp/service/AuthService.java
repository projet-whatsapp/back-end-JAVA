
package com.whatsapp.service;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.User;
import org.mindrot.jbcrypt.BCrypt;

public class AuthService {

    private final UserDAO userDAO = new UserDAO();

    // Utilisateur actuellement connecté
    private User currentUser;

    // 1. INSCRIPTION
    public String register(User user) {

        // Vérifier si l'utilisateur est null
        if (user == null) {
            return "Informations invalides !";
        }

        // Vérifier les champs obligatoires
        if (user.getUsername() == null ||
                user.getFullName() == null ||
                user.getPhoneNumber() == null ||
                user.getPassword() == null) {

            return "Tous les champs sont obligatoires !";
        }

        // Vérifier les champs vides
        if (user.getUsername().trim().isEmpty() ||
                user.getFullName().trim().isEmpty() ||
                user.getPhoneNumber().trim().isEmpty() ||
                user.getPassword().trim().isEmpty()) {

            return "Veuillez remplir tous les champs !";
        }

        // Vérifier la longueur du mot de passe
        if (user.getPassword().length() < 8) {
            return "Le mot de passe doit contenir au moins 8 caractères !";
        }

        // Préparer les informations
        user.setUsername(user.getUsername().trim());
        user.setFullName(user.getFullName().trim());
        user.setPhoneNumber(user.getPhoneNumber().trim());
        user.setOnline(false);

        // Enregistrer l'utilisateur
        if (userDAO.addUser(user)) {
            return "Inscription réussie !";
        }

        return "Erreur : numéro déjà utilisé ou problème lors de l'inscription !";
    }

    // 2. AUTHENTIFICATION (LOGIN)

    public String login(String phoneNumber, String password) {

        // Vérifier si un utilisateur est déjà connecté
        if (currentUser != null) {
            return "Un utilisateur est déjà connecté !";
        }

        // Vérifier les champs
        if (phoneNumber == null || password == null ||
                phoneNumber.trim().isEmpty() || password.trim().isEmpty()) {

            return "Veuillez remplir tous les champs !";
        }

        try {
            // Rechercher l'utilisateur par numéro
            User user = userDAO.findByPhoneNumber(phoneNumber.trim());

            if (user == null) {
                return "Numéro ou mot de passe incorrect !";
            }

            // Vérifier le mot de passe avec BCrypt
            if (!BCrypt.checkpw(password, user.getPassword())) {
                return "Numéro ou mot de passe incorrect !";
            }

            // Mettre l'utilisateur en ligne
            if (!userDAO.updateUserStatus(user.getId(), true)) {
                return "Erreur lors de la connexion !";
            }

            // Enregistrer la session
            currentUser = user;
            currentUser.setOnline(true);

            return "Connexion réussie !";

        } catch (Exception e) {
            e.printStackTrace();
            return "Erreur lors de la connexion !";
        }
    }


    // 3. DECONNEXION (LOGOUT)
    public String logout() {

        // Vérifier si un utilisateur est connecté
        if (currentUser == null) {
            return "Aucun utilisateur connecté !";
        }

        try {
            // Mettre l'utilisateur hors ligne
            if (!userDAO.updateUserStatus(currentUser.getId(), false)) {
                return "Erreur lors de la déconnexion !";
            }

            // Fermer la session
            currentUser.setOnline(false);
            currentUser = null;

            return "Déconnexion réussie !";

        } catch (Exception e) {
            e.printStackTrace();
            return "Erreur lors de la déconnexion !";
        }
    }

    // 4. Récupérer l'utilisateur connecté
    public User getCurrentUser() {
        return currentUser;
    }

    // 5. Vérifier si un utilisateur est connecté
    public boolean isLoggedIn() {
        return currentUser != null;
    }
}
