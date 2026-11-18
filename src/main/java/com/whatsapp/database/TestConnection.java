
package com.whatsapp.database;

import java.sql.Connection;

public class TestConnection {

    public static void main(String[] args) {

        DatabaseConnection db = new DatabaseConnection();

        Connection con = db.seConnecter();

        if (con != null) {
            System.out.println("Test de connexion réussi !");
        } else {
            System.out.println("Échec de la connexion !");
        }
    }
}
