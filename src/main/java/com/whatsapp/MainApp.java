
package com.whatsapp;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.net.URL;
import com.whatsapp.controller.MainViewController;
import com.whatsapp.ui.ChatSession;

public class MainApp extends Application {

    private MainViewController controller;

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

        FXMLLoader loader = new FXMLLoader(fxml);
        Parent root = loader.load();
        controller = loader.getController();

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

    @Override
    public void stop() {
        if (controller != null) controller.close();
        ChatSession.getInstance().close();
    }
}
