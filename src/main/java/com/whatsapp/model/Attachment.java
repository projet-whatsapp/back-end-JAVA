package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class Attachment {
    private long id;
    private long messageId;
    private String fileName;
    private String storedName;
    private String filePath;
    private FileType fileType;
    private String mimeType;
    private Long fileSize;
    private LocalDateTime uploadedAt;
}
