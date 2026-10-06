package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Track;
import com.vergibtnix.motograph.repository.TrackRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class GpxService {

    private final TrackRepository trackRepository;

    public GpxService(TrackRepository trackRepository) {
        this.trackRepository = trackRepository;
    }

    public String processGpxFile(MultipartFile file) {
        // Hier später: GPX Parser (JPX), Höhenmeter, Distanz, etc.
        if (file.isEmpty()) {
            return "GPX file is empty";
        }

        // Dummy‑Return bis Parser implementiert ist
        return "GPX file '" + file.getOriginalFilename() + "' uploaded successfully";
    }

    public Track getTrack(Long id) {
        return trackRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Track not found: " + id));
    }
}
