package com.andromeda.almach.messaging;

import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class MessagingController {
    private static final String KEY = "Idempotency-Key";
    private final MessageChannels channels;
    private final Conversations conversations;
    private final InboundEvents events;
    private final MessageMedia media;
    private final WhatsAppGateway whatsApp;

    MessagingController(MessageChannels channels, Conversations conversations, InboundEvents events, MessageMedia media, WhatsAppGateway whatsApp) {
        this.channels = channels;
        this.conversations = conversations;
        this.events = events;
        this.media = media;
        this.whatsApp = whatsApp;
    }

    /** Meta checks the address once, when it is registered in the app panel. */
    @GetMapping(value = "/messaging/webhook", produces = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode,
                                  @RequestParam(name = "hub.verify_token", required = false) String token,
                                  @RequestParam(name = "hub.challenge", required = false) String challenge) {
        boolean valid = "subscribe".equals(mode) && challenge != null && challenge.matches("[A-Za-z0-9_-]{1,200}") && whatsApp.verifies(token);
        return valid ? ResponseEntity.ok(challenge) : ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @PostMapping("/messaging/webhook")
    void receive(@RequestBody byte[] body, @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
        events.receive(body, signature);
    }

    @GetMapping("/message-channels")
    Object channels() {
        return channels.list();
    }

    @PostMapping("/message-channels/whatsapp/signup")
    @ResponseStatus(HttpStatus.CREATED)
    Object connect(@Valid @RequestBody MessagingRequests.Signup input) {
        return channels.connectWithSignup(input);
    }

    @PostMapping("/message-channels/whatsapp/token")
    @ResponseStatus(HttpStatus.CREATED)
    Object connect(@Valid @RequestBody MessagingRequests.TokenConnection input) {
        return channels.connectWithToken(input);
    }

    @DeleteMapping("/message-channels/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disconnect(@PathVariable UUID id) {
        channels.disconnect(id);
    }

    @GetMapping("/message-channels/{id}/templates")
    Object templates(@PathVariable UUID id) {
        return channels.templates(id);
    }

    @GetMapping("/conversations")
    Object list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size, @RequestParam(required = false) String status,
                @RequestParam(required = false) String assignee, @RequestParam(required = false) String q, @RequestParam(required = false) UUID customerId) {
        return conversations.list(page, size, status, assignee, q, customerId);
    }

    @GetMapping("/conversations/unread")
    Object unread() {
        return conversations.unread();
    }

    @GetMapping("/conversations/assignees")
    Object assignees() {
        return conversations.assignees();
    }

    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    Object start(@Valid @RequestBody MessagingRequests.NewConversation input) {
        return conversations.start(input);
    }

    @GetMapping("/conversations/{id}")
    Object get(@PathVariable UUID id) {
        return conversations.get(id);
    }

    @GetMapping("/conversations/{id}/messages")
    Object messages(@PathVariable UUID id, @RequestParam(required = false) UUID before, @RequestParam(defaultValue = "40") int size) {
        return conversations.messages(id, before, size);
    }

    @PostMapping("/conversations/{id}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    Object send(@PathVariable UUID id, @Valid @RequestBody MessagingRequests.Text input, @RequestHeader(value = KEY, required = false) String key) {
        return conversations.sendText(id, input, key);
    }

    @PostMapping("/conversations/{id}/templates")
    @ResponseStatus(HttpStatus.CREATED)
    Object send(@PathVariable UUID id, @Valid @RequestBody MessagingRequests.TemplateMessage input, @RequestHeader(value = KEY, required = false) String key) {
        return conversations.sendTemplate(id, input, key);
    }

    @PostMapping("/conversations/{id}/attachments")
    @ResponseStatus(HttpStatus.CREATED)
    Object send(@PathVariable UUID id, @Valid @RequestBody MessagingRequests.Attachment input, @RequestHeader(value = KEY, required = false) String key) {
        return conversations.sendAttachment(id, input, key);
    }

    @PostMapping("/conversations/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@PathVariable UUID id) {
        conversations.markRead(id);
    }

    @PutMapping("/conversations/{id}/status")
    Object status(@PathVariable UUID id, @Valid @RequestBody MessagingRequests.Status input) {
        return conversations.changeStatus(id, input.status());
    }

    @PutMapping("/conversations/{id}/assignee")
    Object assign(@PathVariable UUID id, @RequestBody MessagingRequests.Assignee input) {
        return conversations.assign(id, input.userId());
    }

    @PutMapping("/conversations/{id}/customer")
    Object customer(@PathVariable UUID id, @RequestBody MessagingRequests.Customer input) {
        return conversations.linkCustomer(id, input.customerId());
    }

    @GetMapping("/messages/{id}/media")
    ResponseEntity<byte[]> media(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String known) {
        // The file of a message never changes. The browser keeps it, but asks every time whether this person may still see it.
        String tag = "\"" + id + "\"";
        var cache = CacheControl.noCache().cachePrivate();
        if (tag.equals(known)) {
            media.authorize(id);
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(tag).cacheControl(cache).build();
        }
        var file = media.read(id);
        boolean inline = MediaFile.inline(file.type());
        var disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.name() == null || file.name().isBlank() ? "arquivo" : file.name(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString()).header("X-Content-Type-Options", "nosniff")
                .eTag(tag).cacheControl(cache).contentType(inline ? MediaType.parseMediaType(file.type()) : MediaType.APPLICATION_OCTET_STREAM).body(file.content());
    }
}
