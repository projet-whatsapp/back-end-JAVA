
FROM maven:3.9-eclipse-temurin-21-jammy

WORKDIR /app

# JavaFX needs native GTK, OpenGL and X11 libraries. Xvfb provides a virtual
# display; noVNC makes that display accessible from a browser on the host.
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        libasound2 \
        libfontconfig1 \
        libfreetype6 \
        libgl1 \
        libgtk-3-0 \
        libx11-xcb1 \
        libxext6 \
        libxi6 \
        libxrender1 \
        libxtst6 \
        novnc \
        websockify \
        x11vnc \
        xvfb \
    && rm -rf /var/lib/apt/lists/*

COPY pom.xml ./
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests package

COPY docker/start-whatsapp.sh /usr/local/bin/start-whatsapp
RUN sed -i 's/\r$//' /usr/local/bin/start-whatsapp

ENV JAVA_TOOL_OPTIONS="-Dprism.order=sw"
EXPOSE 6080

CMD ["sh", "/usr/local/bin/start-whatsapp"]
