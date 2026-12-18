package com.intellihire.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.intellihire.dto.JobMatchResponse;
import com.intellihire.dto.ParsedResumeDTO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class AiService {

    @Value("${groq.api.key}")
    private String groqApiKey;

    @Value("${groq.api.url:https://api.groq.com/openai/v1/chat/completions}")
    private String groqApiUrl;

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ParsedResumeDTO parseResumeWithGemini(String resumeText) {
        String systemPrompt = """
                You are a strict resume parser. Extract ONLY facts explicitly present in the provided resume text.
                Do NOT invent, assume, or add any skill, degree, or experience not written in the text.
                If a field is missing from the resume text, return an empty array [], 0, or "Not specified".
                Return ONLY a valid raw JSON object with this exact schema (no markdown, no explanation):
                {
                  "skills": array of strings found explicitly in the resume,
                  "yearsOfExperience": integer (total full-time or internship years; use 0 for freshers or < 1 year),
                  "education": string (highest degree and institution exactly as written, or "Not specified")
                }
                """;

        String rawResponse = callGroq(systemPrompt, "Resume Text:\n" + resumeText);
        System.out.println("RAW GROQ PARSE RESPONSE: " + rawResponse);

        JsonNode json = parseJson(rawResponse);
        ParsedResumeDTO dto = new ParsedResumeDTO();

        List<String> skills = new ArrayList<>();
        if (json.has("skills") && json.get("skills").isArray()) {
            for (JsonNode node : json.get("skills")) {
                String skill = node.asText("").trim();
                if (!skill.isEmpty()) {
                    skills.add(skill);
                }
            }
        }
        dto.setSkills(skills);
        dto.setYearsOfExperience(json.path("yearsOfExperience").asInt(0));
        dto.setEducation(json.path("education").asText("Not specified"));

        return dto;
    }

    public JobMatchResponse matchResumeWithJob(String resumeText, String jobDescription) {
        String systemPrompt = """
                You are a strict ATS evaluator. Compare the candidate's actual resume text against the job description.
                Rules:
                1. "matchingSkills" must contain ONLY skills required by the job description that are ALSO present in the resume text.
                2. "missingSkills" must contain ONLY skills explicitly mentioned in the job description that are ABSENT from the resume text. Never invent extra missing skills not in the job description.
                3. If the resume text has no overlap with the job description, give a very low matchPercentage (0 to 15).
                4. Keep "feedback" factual, concise (1-2 sentences), and specific to this resume and this job description.
                Return ONLY a valid raw JSON object with this exact schema (no markdown, no explanation):
                {
                  "matchPercentage": integer between 0 and 100,
                  "matchingSkills": array of strings,
                  "missingSkills": array of strings,
                  "feedback": string
                }
                """;

        String userPrompt = "Resume Text:\n" + resumeText + "\n\nJob Description:\n" + jobDescription;
        String rawResponse = callGroq(systemPrompt, userPrompt);
        System.out.println("RAW GROQ MATCH RESPONSE: " + rawResponse);

        JsonNode json = parseJson(rawResponse);
        JobMatchResponse response = new JobMatchResponse();

        response.setMatchPercentage(json.path("matchPercentage").asInt(0));

        List<String> matchingSkills = new ArrayList<>();
        if (json.has("matchingSkills") && json.get("matchingSkills").isArray()) {
            for (JsonNode node : json.get("matchingSkills")) {
                String skill = node.asText("").trim();
                if (!skill.isEmpty()) {
                    matchingSkills.add(skill);
                }
            }
        }
        response.setMatchingSkills(matchingSkills);

        List<String> missingSkills = new ArrayList<>();
        if (json.has("missingSkills") && json.get("missingSkills").isArray()) {
            for (JsonNode node : json.get("missingSkills")) {
                String skill = node.asText("").trim();
                if (!skill.isEmpty()) {
                    missingSkills.add(skill);
                }
            }
        }
        response.setMissingSkills(missingSkills);

        response.setFeedback(json.path("feedback").asText("No feedback generated."));

        return response;
    }

    private String callGroq(String systemPrompt, String userPrompt) {
        if (groqApiKey == null || groqApiKey.isBlank() || groqApiKey.equals("your_groq_api_key_here")) {
            throw new IllegalStateException("GROQ_API_KEY is missing or not configured.");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(groqApiKey);

        Map<String, Object> body = Map.of(
                "model", "llama-3.3-70b-versatile",
                "temperature", 0.0,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)
                )
        );

        var request = new HttpEntity<>(body, headers);
        ResponseEntity<String> response = restTemplate.postForEntity(groqApiUrl, request, String.class);

        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new RuntimeException("Groq API call failed with status: " + response.getStatusCode());
        }

        try {
            JsonNode root = objectMapper.readTree(response.getBody());
            return root.path("choices").path(0).path("message").path("content").asText();
        } catch (Exception e) {
            throw new RuntimeException("Failed to read Groq API response payload: " + e.getMessage(), e);
        }
    }

    private JsonNode parseJson(String content) {
        try {
            String cleaned = content.trim();
            if (cleaned.startsWith("```")) {
                cleaned = cleaned.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
            }
            return objectMapper.readTree(cleaned);
        } catch (Exception e) {
            throw new RuntimeException("Groq returned invalid JSON: " + content, e);
        }
    }
}