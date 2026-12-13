package fu.hl.g64.motorflow.common.config;

import fu.hl.g64.motorflow.common.text.CleanText;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

import java.beans.PropertyEditorSupport;

/** Request parameters and path variables get the same cleaning as JSON text (see {@link CleanText}). */
@ControllerAdvice
public class CleanTextBinding {

    @InitBinder
    void cleanText(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(CleanText.of(text));
            }
        });
    }
}
