package ch.hayai.example.springboot;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * The demo controller is a pass-through: Hayai's status, body and content
 * type must reach the caller unchanged, including {@code 422} validation
 * diagnostics. Standalone MockMvc exercises the real mappings without
 * starting a server or touching the network; the Hayai client is mocked.
 */
class ExampleControllerTest {

    private HayaiDocumentClient hayai;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        hayai = mock(HayaiDocumentClient.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ExampleController(hayai)).build();
    }

    @Test
    void formatsPassesThrough() throws Exception {
        when(hayai.formats()).thenReturn(ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body("[\"UBL_2_1\"]".getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(get("/example/formats"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().string("[\"UBL_2_1\"]"));
    }

    @Test
    void detectPassesThrough422Diagnostics() throws Exception {
        byte[] document = "<invoice/>".getBytes(StandardCharsets.UTF_8);
        when(hayai.detect(eq(document), eq(MediaType.APPLICATION_XML)))
                .thenReturn(ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"VALIDATION_FAILED\"}".getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(post("/example/detect")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(document))
                .andExpect(status().is(422))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"code\":\"VALIDATION_FAILED\"}"));
    }

    @Test
    void convertForwardsTargetFormatAndDocument() throws Exception {
        byte[] document = "<invoice/>".getBytes(StandardCharsets.UTF_8);
        when(hayai.convert(eq("UBL_2_1"), eq(document), any()))
                .thenReturn(ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_XML)
                        .body("<ubl/>".getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(post("/example/convert")
                        .param("targetFormat", "UBL_2_1")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(document))
                .andExpect(status().isOk())
                .andExpect(content().string("<ubl/>"));

        verify(hayai).convert(eq("UBL_2_1"), eq(document), eq(MediaType.APPLICATION_XML));
    }
}
