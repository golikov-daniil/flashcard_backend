package com.flashcardgroup.flashcard_backend.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class DictionaryEvidenceServiceTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void extractsAlkezhFromPublicDomainDictionaryRatherThanPageHeader() throws Exception {
        var page = json.readTree("""
                {"parse":{"title":"СУМ (Яворницький)/алькеж","text":"<div><div id='headertemplate'>unrelated heading</div><div class='prp-pages-output'><p><b>Алькеж</b>, боковая комната в хате.</p></div></div>"}}
                """);
        var evidence = DictionaryEvidenceService.parseWikisource("алькеж", page);
        assertThat(evidence.text()).contains("боковая комната").doesNotContain("unrelated heading");
        assertThat(evidence.url()).startsWith("https://uk.wikisource.org/wiki/");
        assertThat(DictionaryEvidenceService.parseWikisource("інше", page)).isNull();
    }

    @Test
    void acceptsExactRareWordAndInflectionButRejectsCloseAndEmptyEntries() throws Exception {
        var entities = json.readTree("""
                {"entities":{
                  "L1":{"lemmas":{"en":{"value":"petrichor"}},"senses":[{"glosses":{"en":{"value":"the smell of rain on dry ground"}}}]},
                  "L2":{"lemmas":{"en":{"value":"serendipity"}},"senses":[{"glosses":{"en":{"value":"a fortunate discovery"}}}]},
                  "L3":{"lemmas":{"en":{"value":"slip"}},"forms":[{"representations":{"en":{"value":"slipped"}}}],"senses":[{"glosses":{"en":{"value":"to slide"}}}]},
                  "L4":{"lemmas":{"en":{"value":"petrichors"}},"senses":[{"glosses":{"en":{"value":"different word"}}}]},
                  "L5":{"lemmas":{"en":{"value":"petrichor"}},"senses":[]}
                }}
                """);
        assertThat(DictionaryEvidenceService.parseWikidata("petrichor", "en", entities)).singleElement()
                .satisfies(source -> assertThat(source.text()).contains("smell of rain"));
        assertThat(DictionaryEvidenceService.parseWikidata("serendipity", "en", entities)).singleElement()
                .satisfies(source -> assertThat(source.text()).contains("fortunate discovery"));
        assertThat(DictionaryEvidenceService.parseWikidata("slipped", "en", entities)).hasSize(1);
        assertThat(DictionaryEvidenceService.parseWikidata("petrichorr", "en", entities)).isEmpty();
        assertThat(DictionaryEvidenceService.parseWikidata("Petrichor", "en", entities)).isEmpty();
        assertThat(DictionaryEvidenceService.parseWikidata("petrichor", "uk", entities)).isEmpty();
    }

    @Test
    void selectsUkrainianDictionaryOnlyForUkrainianAndSkipsUnknownLanguage() throws Exception {
        var service = org.mockito.Mockito.spy(new DictionaryEvidenceService());
        org.mockito.Mockito.doReturn(json.readTree("{}" )).when(service).get(org.mockito.ArgumentMatchers.anyString());
        assertThat(service.find("слово", null)).isEmpty();
        org.mockito.Mockito.verify(service, org.mockito.Mockito.never()).get(org.mockito.ArgumentMatchers.anyString());
        service.find("слово", "ru");
        org.mockito.Mockito.verify(service, org.mockito.Mockito.never()).get(org.mockito.ArgumentMatchers.startsWith("https://uk.wikisource.org/"));
        service.find("слово", "uk");
        org.mockito.Mockito.verify(service).get(org.mockito.ArgumentMatchers.startsWith("https://uk.wikisource.org/"));
    }

    @Test
    void homographsUseOnlyTheSelectedLanguage() throws Exception {
        var entities = json.readTree("""
                {"entities":{
                  "L1":{"lemmas":{"en":{"value":"gift"}},"senses":[{"glosses":{"en":{"value":"a present"}}}]},
                  "L2":{"lemmas":{"de":{"value":"gift"}},"senses":[{"glosses":{"en":{"value":"poison"}}}]}
                }}
                """);
        assertThat(DictionaryEvidenceService.parseWikidata("gift", "en", entities)).singleElement()
                .satisfies(source -> assertThat(source.text()).contains("present").doesNotContain("poison"));
        assertThat(DictionaryEvidenceService.parseWikidata("gift", "de", entities)).singleElement()
                .satisfies(source -> assertThat(source.text()).contains("poison").doesNotContain("present"));
        assertThat(DictionaryEvidenceService.parseWikidata("gift", "fr", entities)).isEmpty();
    }

    @Test
    void exactItemDescriptionProvidesEvidenceForNalisnyky() throws Exception {
        var items = json.readTree("""
                {"search":[
                  {"id":"Q96249487","label":"налисники","description":"млинці з начинкою",
                   "match":{"type":"label","language":"uk","text":"налисники"}},
                  {"id":"Q2","label":"налисники","description":"wrong language",
                   "match":{"type":"label","language":"ru","text":"налисники"}},
                  {"id":"Q3","label":"налисники","description":"alias only",
                   "match":{"type":"alias","language":"uk","text":"налисники"}},
                  {"id":"Q4","label":"налисники","description":"",
                   "match":{"type":"label","language":"uk","text":"налисники"}},
                  {"id":"Q5","label":"інша назва","description":"different label",
                   "match":{"type":"label","language":"uk","text":"налисники"}}
                ]}
                """);
        assertThat(DictionaryEvidenceService.parseWikidataItems("налисники", "uk", items))
                .singleElement().satisfies(source -> {
                    assertThat(source.url()).isEqualTo("https://www.wikidata.org/wiki/Q96249487");
                    assertThat(source.text()).contains("млинці з начинкою");
                });
        assertThat(DictionaryEvidenceService.parseWikidataItems("налисник", "uk", items)).isEmpty();
    }

    @Test
    void fallsBackToExactWikidataItemWhenNoLexemeOrDictionaryEntryExists() throws Exception {
        var service = org.mockito.Mockito.spy(new DictionaryEvidenceService());
        org.mockito.Mockito.doReturn(json.readTree("{}"))
                .when(service).get(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.doReturn(json.readTree("""
                {"search":[{"id":"Q96249487","label":"налисники","description":"млинці з начинкою",
                "match":{"type":"label","language":"uk","text":"налисники"}}]}
                """)).when(service).get(org.mockito.ArgumentMatchers.contains("action=wbsearchentities"));
        assertThat(service.find("налисники", "uk")).singleElement()
                .satisfies(source -> assertThat(source.url()).endsWith("Q96249487"));
    }
}
