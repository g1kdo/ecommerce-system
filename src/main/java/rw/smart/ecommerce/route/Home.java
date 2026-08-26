package rw.smart.ecommerce.route;

import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class Home {

    /**
     * The dashboard rather than the API console.
     *
     * Until Phase 5 there was no rendered page to land on, so the OpenAPI console
     * was the only sensible destination. Now there is one, and it is behind
     * authentication — an anonymous visitor is bounced to {@code /login} by the
     * web chain, which is a better first impression of the application than a
     * schema browser. The API docs stay one click away in the page header.
     */
    @GetMapping("/")
    public String root() {
        return "redirect:/dashboard";
    }

    @GetMapping("/favicon.ico")
    public ResponseEntity<Void> favicon() {
        return ResponseEntity.noContent().build();
    }
}
