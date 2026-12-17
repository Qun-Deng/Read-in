package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.config.EpubUploadConfig;
import com.readingagent.modules.book.service.EpubFileValidator;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;
import static org.assertj.core.api.Assertions.assertThat;

/** Read-only corpus check. Never registers accounts, writes books or sends model requests. */
@EnabledIfEnvironmentVariable(named="READIN_EVAL_HOME",matches=".+")
class ArchiveCompatibilityIT {
    @Test void allPinnedEditionsStillValidateAndParse() throws Exception {
        Path home=Path.of(System.getenv("READIN_EVAL_HOME"));
        var books=new ObjectMapper().readTree(Path.of("../eval/part7/manifest.json").toFile()).required("books");
        var props=new MultipartProperties();
        props.setMaxFileSize(DataSize.ofMegabytes(200));
        var config=new EpubUploadConfig(props);
        var validator=new EpubFileValidator(config);
        var parser=new EpubParserService(config);
        assertThat(books.size()).isEqualTo(8);
        for(var book:books) {
            String name=book.required("id").asText()+".epub";
            Path file=home.resolve(name);
            try(var input=Files.newInputStream(file)) {
                var data=validator.validate(new MockMultipartFile("file",name,"application/epub+zip",input));
                assertThat(data.fileHash()).isEqualTo(book.required("sha256").asText());
            }
            var chunks=parser.parse(Files.newInputStream(file));
            assertThat(chunks).isNotEmpty();
            System.out.println("Verified "+name+": "+chunks.size()+" chunks");
        }
    }
}
