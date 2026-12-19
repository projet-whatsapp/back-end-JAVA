
package com.whatsapp.test;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.User;

public class TestUserDAO {

    public static void main(String[] args) {

        UserDAO dao = new UserDAO();

        // 1. Ajouter un utilisateur avec une photo
        User u1 = new User(
                "ikram2026",
                "Ikram Tounly",
                "0698765412",
                "password123",
                "images/mcd.jpeg"
        );
        boolean ajout = dao.addUser(u1);

        if (ajout) {
            System.out.println("Utilisateur ajouté avec succès !");
        } else {
            System.out.println("Échec de l'ajout !");
        }

        // 2. Tester le numéro de téléphone en double
        User u2 = new User(
                "ikram2027",
                "Ikram Test",
                "0612345678",
                "password456",
                "C:/Users/User/Pictures/test.jpg"
        );

        boolean ajoutDoublon = dao.addUser(u2);

        if (ajoutDoublon) {
            System.out.println("Erreur : numéro accepté deux fois !");
        } else {
            System.out.println("Numéro déjà utilisé : inscription refusée !");
        }

        // 3. Rechercher par numéro de téléphone
        User user = dao.findByPhoneNumber("0612345678");

        if (user != null) {
            System.out.println("\nUtilisateur trouvé :");
            System.out.println(user);
            System.out.println("Photo : " + user.getProfilePicture());
        } else {
            System.out.println("Utilisateur introuvable !");
        }

        // 4. Afficher tous les utilisateurs
        System.out.println("\nListe des utilisateurs :");

        for (User u : dao.findAll()) {
            System.out.println(u);
        }
    }
}
