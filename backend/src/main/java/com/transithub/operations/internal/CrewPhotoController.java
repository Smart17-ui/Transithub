package com.transithub.operations.internal;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.transithub.shared.web.ProblemCodes;

/** Crew photos (Release 4 step 3): drivers and conductors. */
@RestController
class CrewPhotoController {

    private final CrewPhotoService photos;

    CrewPhotoController(CrewPhotoService photos) {
        this.photos = photos;
    }

    @GetMapping("/api/v1/crew/photos")
    List<CrewPhotoService.PhotoStamp> photos() {
        return photos.photos();
    }

    /** The picture, never run as anything else ({@code nosniff}); the app adds the change time to the address. */
    @GetMapping("/api/v1/crew/{personId}/photo")
    ResponseEntity<byte[]> photo(@PathVariable UUID personId) {
        return photos.photo(personId)
                .map(p -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(p.mediaType()))
                        .header("X-Content-Type-Options", "nosniff")
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
                        .body(p.content()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PutMapping(path = "/api/v1/crew/{personId}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CrewPhotoService.PhotoStamp setPhoto(@PathVariable UUID personId, @RequestPart("file") MultipartFile file) throws IOException {
        return photos.setPhoto(personId, file.getBytes());
    }

    @DeleteMapping("/api/v1/crew/{personId}/photo")
    ResponseEntity<Void> removePhoto(@PathVariable UUID personId) {
        photos.removePhoto(personId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(NetworkService.NetworkRuleException.class)
    ProblemDetail rule(NetworkService.NetworkRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(),
                NetworkController.NETWORK_RULE);
    }
}
