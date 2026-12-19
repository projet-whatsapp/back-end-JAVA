
package com.whatsapp.test;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.User;
import org.mindrot.jbcrypt.BCrypt;

import java.util.List;
import java.util.Random;

public class TestUserDAO {

    public static void main(String[] args) {

        UserDAO dao = new UserDAO();

        // Générer un numéro de téléphone unique de 10 chiffres
        Random random = new Random();

        String phone;
        do {
            phone = "06" + String.format("%08d", random.nextInt(100000000));
        } while (dao.findByPhoneNumber(phone) != null);

        String username = "testUser_" + System.currentTimeMillis();

        System.out.println("Numéro généré : " + phone);
        System.out.println("Longueur : " + phone.length());

        // =====================================
        // 1. TESTER L'AJOUT D'UN UTILISATEUR
        // =====================================

        System.out.println("\n===== TEST 1 : AJOUT UTILISATEUR =====");

        User u1 = new User(
                username,
                "Utilisateur Test",
                phone,
                "password123",
                "images/test.jpg"
        );

        boolean ajout = dao.addUser(u1);

        if (ajout) {
            System.out.println("Utilisateur ajouté avec succès !");
        } else {
            System.out.println("Échec de l'ajout !");
            return;
        }

        // =====================================
        // 2. TESTER LE MOT DE PASSE HASHÉ
        // =====================================

        System.out.println("\n===== TEST 2 : HASHAGE PASSWORD =====");

        User savedUser = dao.findByPhoneNumber(phone);

        if (savedUser != null &&
                !savedUser.getPassword().equals("password123") &&
                BCrypt.checkpw("password123", savedUser.getPassword())) {

            System.out.println("Mot de passe correctement hashé !");
        } else {
            System.out.println("Erreur de hashage !");
        }

        // =====================================
        // 3. TESTER LE NUMERO EN DOUBLE
        // =====================================

        System.out.println("\n===== TEST 3 : NUMERO EN DOUBLE =====");

        User u2 = new User(
                "anotherUser",
                "Autre Utilisateur",
                phone,
                "password456",
                null
        );

        boolean doublon = dao.addUser(u2);

        System.out.println(!doublon
                ? "Numéro déjà utilisé : inscription refusée !"
                : "Erreur : numéro accepté deux fois !");

        // =====================================
        // 4. RECHERCHER PAR NUMERO
        // =====================================

        System.out.println("\n===== TEST 4 : RECHERCHE UTILISATEUR =====");

        User user = dao.findByPhoneNumber(phone);

        if (user != null) {
            System.out.println("Utilisateur trouvé !");
            System.out.println(user);
            System.out.println("Photo : " + user.getProfilePicture());
        } else {
            System.out.println("Utilisateur introuvable !");
        }

        // =====================================
        // 5. NUMERO INEXISTANT
        // =====================================

        System.out.println("\n===== TEST 5 : NUMERO INEXISTANT =====");

        User unknown = dao.findByPhoneNumber("0600000000");

        System.out.println(unknown == null
                ? "Aucun utilisateur trouvé : test réussi !"
                : "Erreur : utilisateur inattendu !");

        // =====================================
        // 6. AFFICHER TOUS LES UTILISATEURS
        // =====================================

        System.out.println("\n===== TEST 6 : LISTE UTILISATEURS =====");

        List<User> users = dao.findAll();

        for (User u : users) {
            System.out.println(u);
        }

        // =====================================
        // 7. MODIFIER UN UTILISATEUR
        // =====================================

        System.out.println("\n===== TEST 7 : MODIFICATION =====");

        savedUser = dao.findByPhoneNumber(phone);

        if (savedUser != null) {

            savedUser.setUsername("nouveauUsername");
            savedUser.setFullName("Nouveau Nom");

            boolean modification = dao.updateUser(savedUser);

            System.out.println(modification
                    ? "Utilisateur modifié avec succès !"
                    : "Échec de la modification !");
        }

        // =====================================
        // 8. MODIFIER LE STATUT
        // =====================================

        System.out.println("\n===== TEST 8 : STATUT UTILISATEUR =====");

        savedUser = dao.findByPhoneNumber(phone);

        if (savedUser != null) {

            boolean online = dao.updateUserStatus(
                    savedUser.getId(), true
            );

            System.out.println(online
                    ? "Utilisateur connecté : EN LIGNE"
                    : "Échec du changement de statut !");

            boolean offline = dao.updateUserStatus(
                    savedUser.getId(), false
            );

            System.out.println(offline
                    ? "Utilisateur déconnecté : HORS LIGNE"
                    : "Échec du changement de statut !");
        }

        // =====================================
        // 9. SUPPRIMER L'UTILISATEUR DE TEST
        // =====================================

        System.out.println("\n===== TEST 9 : SUPPRESSION =====");

        savedUser = dao.findByPhoneNumber(phone);

        if (savedUser != null) {

            boolean suppression = dao.deleteUser(savedUser.getId());

            System.out.println(suppression
                    ? "Utilisateur supprimé avec succès !"
                    : "Échec de la suppression !");
        }

        User deleted = dao.findByPhoneNumber(phone);

        System.out.println(deleted == null
                ? "Vérification : utilisateur absent de la base !"
                : "Erreur : utilisateur toujours présent !");

        // =====================================
        // 10. NUMERO DE 10 CHIFFRES
        // =====================================

        System.out.println("\n===== TEST 10 : NUMERO DE 10 CHIFFRES =====");

        User validUser = new User(
                "validUser_" + System.currentTimeMillis(),
                "Utilisateur Valide",
                "0612345678",
                "password123",
                null
        );

        boolean valid = dao.addUser(validUser);

        System.out.println(valid
                ? "Numéro de 10 chiffres accepté !"
                : "Numéro de 10 chiffres refusé (vérifier s'il existe déjà) !");

        if (valid) {
            User temp = dao.findByPhoneNumber("0612345678");
            if (temp != null) {
                dao.deleteUser(temp.getId());
            }
        }

        // =====================================
        // 11. NUMERO DE 9 CHIFFRES
        // =====================================

        System.out.println("\n===== TEST 11 : NUMERO DE 9 CHIFFRES =====");

        User shortPhone = new User(
                "shortUser",
                "Test Numero Court",
                "061234567",
                "password123",
                null
        );

        boolean shortResult = dao.addUser(shortPhone);

        System.out.println(!shortResult
                ? "Numéro de 9 chiffres refusé : test réussi !"
                : "Erreur : numéro de 9 chiffres accepté !");

        // =====================================
        // 12. NUMERO DE 11 CHIFFRES
        // =====================================

        System.out.println("\n===== TEST 12 : NUMERO DE 11 CHIFFRES =====");

        User longPhone = new User(
                "longUser",
                "Test Numero Long",
                "06123456789",
                "password123",
                null
        );

        boolean longResult = dao.addUser(longPhone);

        System.out.println(!longResult
                ? "Numéro de 11 chiffres refusé : test réussi !"
                : "Erreur : numéro de 11 chiffres accepté !");

        // =====================================
        // 13. NUMERO CONTENANT UNE LETTRE
        // =====================================

        System.out.println("\n===== TEST 13 : NUMERO AVEC LETTRE =====");

        User letterPhone = new User(
                "letterUser",
                "Test Numero Lettre",
                "06123A5678",
                "password123",
                null
        );

        boolean letterResult = dao.addUser(letterPhone);

        System.out.println(!letterResult
                ? "Numéro contenant une lettre refusé : test réussi !"
                : "Erreur : numéro avec lettre accepté !");

        // =====================================
        // 14. NUMERO VIDE
        // =====================================

        System.out.println("\n===== TEST 14 : NUMERO VIDE =====");

        User emptyPhone = new User(
                "emptyUser",
                "Test Numero Vide",
                "",
                "password123",
                null
        );

        boolean emptyResult = dao.addUser(emptyPhone);

        System.out.println(!emptyResult
                ? "Numéro vide refusé : test réussi !"
                : "Erreur : numéro vide accepté !");

        // =====================================
        // FIN DES TESTS
        // =====================================

        System.out.println("\n===== FIN DES TESTS USERDAO =====");
    }
}
