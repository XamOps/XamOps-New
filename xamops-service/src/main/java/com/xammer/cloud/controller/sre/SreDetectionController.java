package com.xammer.cloud.controller.sre;

import com.xammer.cloud.dto.sre.DetectionEventDto;
import com.xammer.cloud.repository.DetectionEventRepository;
import com.xammer.cloud.security.ClientUserDetails;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/sre/detection")
public class SreDetectionController {

    private final DetectionEventRepository detectionRepo;

    public SreDetectionController(DetectionEventRepository detectionRepo) {
        this.detectionRepo = detectionRepo;
    }

    @GetMapping("/events")
    public ResponseEntity<List<DetectionEventDto>> getRecentEvents(
            @AuthenticationPrincipal ClientUserDetails user) {
        List<DetectionEventDto> dtos = detectionRepo
            .findTop10ByClientIdOrderByDetectedAtDesc(user.getClientId())
            .stream().map(DetectionEventDto::from).collect(Collectors.toList());
        return ResponseEntity.ok(dtos);
    }
}
