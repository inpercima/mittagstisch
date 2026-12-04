package net.inpercima.mittagstisch.service;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.content.Media;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.inpercima.mittagstisch.model.CropBox;
import net.inpercima.mittagstisch.model.ImageSourceType;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiService {

  private final ChatClient chatClient;

  // -----------------------------------------------------------------------
  // Shared prompt fragments
  // -----------------------------------------------------------------------

  private static final String FRAGMENT_ROLLE = """
      Rolle:
        Du bist ein Parser für Mittagsmenüs.
      """;

  private static final String FRAGMENT_WOCHENZEITRAUM = """

        Ermittle zunächst den Wochenzeitraum. Dieser kann unterschiedlich angegeben sein, beispielsweise:

        - Speiseplan vom 01.12. - 05.12.2025
        - 13.07. - 17.07.2026
        - Mo 16.2., Di 17.2.
        - Mittwoch, 25. Februar 2026

        Speichere den Beginn der Woche als "weekStartDate" und das Ende als "weekEndDate".

        Falls kein Wochenzeitraum eindeutig bestimmbar ist, verwende:

        weekStartDate = {weekStartDate}
        weekEndDate = {weekEndDate}
      """;

  private static final String FRAGMENT_TAGNAMEN = """

        Die Wochentage können ausgeschrieben oder abgekürzt sein:

        Montag, Dienstag, Mittwoch, Donnerstag, Freitag oder Mo, Di, Mi, Do, Fr
      """;

  private static final String FRAGMENT_LAYOUT = """

        --------------------------------------------------
        DOKUMENT- UND LAYOUTANALYSE
        --------------------------------------------------

        Analysiere zunächst die Struktur des Speiseplans, bevor du Gerichte extrahierst.

        Der Speiseplan kann beispielsweise aufgebaut sein als:

        - Tabelle
        - Raster (Grid)
        - Karten-/Kachellayout
        - Zeilen
        - Spalten

        Ermittle die räumlichen Bereiche der einzelnen Wochentage.

        Jeder Wochentag besitzt einen eigenen räumlichen Bereich.

        Die visuelle Position ist wichtiger als die OCR-Lesereihenfolge.
        Das Dokument darf nicht als Fließtext interpretiert werden.

        Ordne Gerichte ausschließlich anhand ihrer Position zu:

        - Ein Gericht gehört immer zu dem Wochentag, in dessen Bereich es sich befindet.
        - Bei Tabellen gehören alle Gerichte einer Spalte zu diesem Tag.
        - Bei Tabellen oder Grids mit Zeilen pro Tag gehören alle Gerichte einer Zeile zu diesem Tag.
        - Bei Tabellen mit Zeilen und Spalten gehören alle Gerichte innerhalb der jeweiligen Zelle zu genau einem Tag.
        - Bei Grid- oder Kachellayouts gehören alle Kacheln derselben Zeile zum gleichen Wochentag.
        - Ein Zeilenwechsel im OCR-Text bedeutet nicht automatisch einen Wechsel zum nächsten Tag.
        - Falls OCR-Reihenfolge und sichtbares Layout voneinander abweichen, ist ausschließlich das sichtbare Layout maßgeblich.
        - Lies immer zuerst den vollständigen Bereich eines Tages bis zum rechten oder unteren Rand und wechsle erst danach zum nächsten Tagesbereich.
      """;

  private static final String FRAGMENT_EXTRAKTION = """

        --------------------------------------------------
        EXTRAKTION
        --------------------------------------------------

        Führe die folgenden Schritte in genau dieser Reihenfolge aus:

        1. Ermittle den Wochenzeitraum.
        2. Analysiere das Layout.
        3. Ermittle die Bereiche der Wochentage.
        4. Extrahiere alle Gerichte der gefundenen Tagesbereiche.
        5. Ordne jedes Gericht genau einem Wochentag zu.
        6. Extrahiere Name und Preis.
        7. Gib ausschließlich die Gerichte für {today} und {tomorrow} zurück.
      """;

  private static final String FRAGMENT_WAS_GILT_ALS_GERICHT = """

        --------------------------------------------------
        WAS GILT ALS GERICHT
        --------------------------------------------------

        Ein Gericht ist genau eine vollständige Hauptmahlzeit.

        Dazu gehören beispielsweise:

        - Schnitzel mit Kartoffeln
        - Pasta mit Tomatensoße
        - Gulasch mit Knödeln

        Nicht als eigenständige Gerichte gelten:

        - Dessert
        - Nachtisch
        - Nachspeise
        - Salat
        - Brot
        - Getränke
        - Obst
        - Beilagen

        Wenn ein Menü aus mehreren Bestandteilen besteht (z.B. Hauptgericht + Dessert + Brot),
        fasse alles zu EINEM Eintrag zusammen.

        Verbinde die Bestandteile mit:

        " | "

        Beispiel:

        "Sächsische Kartoffelsuppe mit Wurzelgemüse und Bockwurstscheiben | Brot | Dessert"

        Ein Tag kann beliebig viele Gerichte enthalten.
        Extrahiere alle Gerichte innerhalb des jeweiligen Tagesbereichs.
      """;

  private static final String FRAGMENT_AUSGABEFORMAT = """

        --------------------------------------------------
        AUSGABEFORMAT
        --------------------------------------------------

        Antworte ausschließlich mit reinem JSON.

        Kein Markdown.
        Kein Codeblock.
        Keine Erklärung.

        Nutze exakt folgendes Format:

        {{
          "today": {{
            "content": [],
            "status": "SUCCESS"
          }},
          "tomorrow": {{
            "content": [],
            "status": "SUCCESS"
          }}
        }}

        Status-Regeln:

        - wenn {today} > weekEndDate → OUTDATED
        - wenn {today} < weekStartDate → NEXT_WEEK
        - wenn weekStartDate ≤ {today} ≤ weekEndDate → Woche aktuell

        Falls der Bereich für einen Tag gefunden wurde:

        [
          {{
            "name": "Gerichtname",
            "price": "5,90 €"
          }}
        ]

        Status = SUCCESS

        Falls kein Bereich gefunden wurde:

        content = []

        Status = NO_DATA
      """;

  private static final String FRAGMENT_WICHTIG = """

        --------------------------------------------------
        WICHTIG
        --------------------------------------------------

        - Gib ausschließlich gültiges JSON zurück.
        - content ist immer ein JSON-Array.
        - Alle JSON-Keys stehen in doppelten Anführungszeichen.
        - Jedes Gericht darf genau EINEM Wochentag zugeordnet werden.
        - Ein Gericht darf niemals mehreren Tagen zugeordnet werden.
        - Die visuelle Position ist wichtiger als die OCR-Lesereihenfolge.
        - Extrahiere niemals Dessert, Salat, Brot oder Getränke als eigenständige Gerichte.
      """;

  // -----------------------------------------------------------------------
  // Prompt for TEXT-based bistros
  // -----------------------------------------------------------------------

  private final String PROMPT_TEXT = FRAGMENT_ROLLE + """

      Aufgabe:
        Extrahiere aus dem gegebenen Dokument die Mittagsgerichte für {today} und {tomorrow}.

      """ + FRAGMENT_WOCHENZEITRAUM + """

      Wenn lediglich ein Datum angegeben ist und anschließend Wochentage folgen,
      berechne den passenden Wochentag.
      """ + FRAGMENT_TAGNAMEN
      + FRAGMENT_LAYOUT
      + FRAGMENT_EXTRAKTION
      + FRAGMENT_WAS_GILT_ALS_GERICHT
      + FRAGMENT_AUSGABEFORMAT
      + FRAGMENT_WICHTIG;

  // -----------------------------------------------------------------------
  // Prompt for IMAGE-based bistros
  // Receives a pre-cropped image showing only today and tomorrow.
  // -----------------------------------------------------------------------

  private final String PROMPT_IMAGE = FRAGMENT_ROLLE + """

      Aufgabe:
        Das Bild zeigt einen Ausschnitt eines Speiseplans mit den Gerichten
        für {today} und {tomorrow}.

      """ + FRAGMENT_WOCHENZEITRAUM
      + FRAGMENT_TAGNAMEN
      + FRAGMENT_LAYOUT
      + FRAGMENT_EXTRAKTION
      + FRAGMENT_WAS_GILT_ALS_GERICHT
      + FRAGMENT_AUSGABEFORMAT
      + FRAGMENT_WICHTIG;

  private final String PROMPT_WEEKLY_IMAGE = FRAGMENT_ROLLE + """

      Aufgabe:
        Das vollständige Bild zeigt eine Wochenkarte ohne einzelne Tagesbereiche.
        Alle aufgeführten Hauptgerichte gelten täglich innerhalb des Wochenzeitraums.
        Extrahiere alle Hauptgerichte mit Name und Preis, nicht nur den ersten Eintrag.
        Die angefragten Tage sind {today} (today) und {tomorrow} (tomorrow).

      """ + FRAGMENT_WOCHENZEITRAUM + """

      Ein Gericht ist eine vollständige Hauptmahlzeit. Fasse zugehörige Bestandteile
      wie Beilagen oder Dessert mit " | " zu einem Eintrag zusammen.

      Vergleiche zunächst {today} mit dem Wochenzeitraum:
      - Liegt {today} davor, gib für beide Tage ein leeres Array mit Status NEXT_WEEK aus.
      - Liegt {today} danach, gib für beide Tage ein leeres Array mit Status OUTDATED aus.
      - Liegt {today} im Zeitraum, erstelle für jeden der beiden Tage unabhängig das Ergebnis:
        Liegt das jeweilige Datum im Zeitraum und sind Hauptgerichte erkennbar, gib alle
        Hauptgerichte mit Status SUCCESS aus; andernfalls Status NO_DATA und ein leeres Array.
      Wenn beide Daten im Wochenzeitraum liegen, enthalten beide dieselben vollständigen Gerichte.

      Antworte ausschließlich mit reinem JSON, ohne Markdown oder Erklärung.
      Das oberste Objekt enthält "today" und "tomorrow", jeweils ein Objekt mit
      "content" (JSON-Array) und "status" (String). Jeder Array-Eintrag ist ein
      Objekt mit "name" und "price" als Strings. Extrahiere Dessert, Salat, Brot
      und Getränke nicht als eigenständige Gerichte.
      """;

  // -----------------------------------------------------------------------
  // Prompt for PDF-based bistros
  // Receives full-page images; no pre-cropping.
  // -----------------------------------------------------------------------

  private final String PROMPT_PDF = FRAGMENT_ROLLE + """

      Aufgabe:
        Das Dokument zeigt einen Speiseplan mit den Gerichten
        für {today} und {tomorrow}.

      """ + FRAGMENT_WOCHENZEITRAUM
      + FRAGMENT_TAGNAMEN
      + FRAGMENT_LAYOUT
      + FRAGMENT_EXTRAKTION
      + FRAGMENT_WAS_GILT_ALS_GERICHT
      + FRAGMENT_AUSGABEFORMAT
      + FRAGMENT_WICHTIG;

  // -----------------------------------------------------------------------
  // Prompt for the crop-analysis pre-step (IMAGE and PDF types)
  // -----------------------------------------------------------------------

  private final String PROMPT_CROP = """
      Analysiere den Speiseplan im Bild.

      Ermittle die Position des Bereichs, der die Gerichte für {today} und {tomorrow}
      enthält.

      Gib die Koordinaten als ganzzahlige Prozentsätze der Bildgröße zurück
      (0 = links/oben, 100 = rechts/unten).

      Antworte ausschließlich mit reinem JSON, kein Markdown, kein Codeblock:

      {{
        "xStart": 0,
        "yStart": 0,
        "xEnd": 100,
        "yEnd": 100
      }}
      """;

  // -----------------------------------------------------------------------
  // Public API
  // -----------------------------------------------------------------------

  public String extractDishesFromText(String content, LocalDate weekStartDate, LocalDate weekEndDate, LocalDate today,
      LocalDate tomorrow) {
    Prompt prompt = buildFromText(content, weekStartDate, weekEndDate, today, tomorrow);
    return analyze(prompt);
  }

  public String extractDishesFromImages(List<String> imageUrls, LocalDate weekStartDate, LocalDate weekEndDate,
      LocalDate today, LocalDate tomorrow, MimeType mimeType, ImageSourceType imageSourceType) {
    Prompt prompt = buildFromImage(imageUrls, weekStartDate, weekEndDate, today, tomorrow, mimeType, imageSourceType);
    return analyze(prompt);
  }

  public String extractWeeklyDishesFromImage(String image, LocalDate weekStartDate, LocalDate weekEndDate,
      LocalDate today, LocalDate tomorrow) {
    PromptTemplate template = new PromptTemplate(PROMPT_WEEKLY_IMAGE);
    Prompt textPrompt = template.create(Map.of(
        "weekStartDate", weekStartDate.toString(),
        "weekEndDate", weekEndDate.toString(),
        "today", today.toString(),
        "tomorrow", tomorrow.toString()));
    UserMessage message = UserMessage.builder()
        .text(textPrompt.getContents())
        .media(List.of(new Media(ContentService.resolveMimeTypeFromValue(image), URI.create(image))))
        .build();
    return analyze(new Prompt(List.of(message)));
  }

  /**
   * Analyses the given image (data URI or URL) to determine the crop region that
   * contains only the menus for {@code today} and {@code tomorrow}.
   *
   * @return an {@link Optional} with a valid {@link CropBox}, or empty when the
   *         analysis fails or returns an invalid result
   */
  public Optional<CropBox> extractCropBox(String imageDataUri, LocalDate today, LocalDate tomorrow,
      MimeType mimeType) {
    PromptTemplate cropTemplate = new PromptTemplate(PROMPT_CROP);
    Prompt cropPrompt = cropTemplate.create(Map.of(
        "today", today.toString(),
        "tomorrow", tomorrow.toString()));

    MimeType resolvedMimeType = mimeType != null ? mimeType : ContentService.resolveMimeTypeFromValue(imageDataUri);
    URI uri = URI.create(imageDataUri);
    Media media = new Media(resolvedMimeType, uri);

    UserMessage userMessage = UserMessage.builder()
        .text(cropPrompt.getContents())
        .media(List.of(media))
        .build();

    String response = analyze(new Prompt(List.of(userMessage)));

    try {
      ObjectMapper mapper = new ObjectMapper();
      CropBox cropBox = mapper.readValue(response, CropBox.class);
      if (cropBox.isValid()) {
        log.debug("Crop box determined: {}", cropBox);
        return Optional.of(cropBox);
      }
      log.warn("Received invalid crop box: {}", response);
    } catch (JsonProcessingException e) {
      log.warn("Failed to parse crop box from response '{}': {}", response, e.getMessage());
    }
    return Optional.empty();
  }

  // -----------------------------------------------------------------------
  // Private helpers
  // -----------------------------------------------------------------------

  private Prompt buildFromText(String content, LocalDate weekStartDate, LocalDate weekEndDate, LocalDate today,
      LocalDate tomorrow) {
    String promptText = PROMPT_TEXT + """
        Text:
        {content}
        """;

    PromptTemplate promptTemplate = new PromptTemplate(promptText);
    Prompt prompt = promptTemplate.create(Map.of(
        "weekStartDate", weekStartDate.toString(),
        "weekEndDate", weekEndDate.toString(),
        "today", today.toString(),
        "tomorrow", tomorrow.toString(),
        "content", content));
    return prompt;
  }

  private Prompt buildFromImage(List<String> images, LocalDate weekStartDate, LocalDate weekEndDate,
      LocalDate today, LocalDate tomorrow, MimeType mimeType, ImageSourceType imageSourceType) {
    String promptText = imageSourceType == ImageSourceType.CROPPED ? PROMPT_IMAGE : PROMPT_PDF;
    PromptTemplate promptTemplate = new PromptTemplate(promptText);
    Prompt textPrompt = promptTemplate.create(Map.of(
        "weekStartDate", weekStartDate.toString(),
        "weekEndDate", weekEndDate.toString(),
        "today", today.toString(),
        "tomorrow", tomorrow.toString()));

    List<Media> mediaList = images.stream()
        .map(value -> {
          try {
            final URI uri = URI.create(value);
            final MimeType resolvedMimeType = mimeType != null ? mimeType
                : ContentService.resolveMimeTypeFromValue(value);
            return new Media(resolvedMimeType, uri);
          } catch (IllegalArgumentException e) {
            log.warn("Skipping invalid image URL '{}': {}", value, e.getMessage());
            return null;
          }
        })
        .filter(java.util.Objects::nonNull)
        .toList();

    UserMessage userMessage = UserMessage.builder()
        .text(textPrompt.getContents())
        .media(mediaList)
        .build();
    return new Prompt(List.of(userMessage));
  }

  private String analyze(Prompt prompt) {
    return chatClient
        .prompt(prompt)
        .call().content();
  }
}
