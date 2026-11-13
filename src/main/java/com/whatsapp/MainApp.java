
package com.whatsapp;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.net.URL;

public class MainApp extends Application {

    @Override
    public void start(Stage stage) throws Exception {

        URL fxml = MainApp.class.getResource(
                "/com/whatsapp/view/layout/main-view.fxml"
        );

        if (fxml == null) {
            throw new IllegalStateException(
                    "Main view FXML was not found!"
            );
        }

        Parent root = FXMLLoader.load(fxml);

        Scene scene = new Scene(root, 1100, 720);

        stage.setTitle("WhatsApp Desktop");

        stage.setMinWidth(850);
        stage.setMinHeight(550);

        stage.setScene(scene);

        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
