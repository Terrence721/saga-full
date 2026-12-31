package com.example.saga.e2e;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import com.example.saga.order.OrderServiceApplication;
import com.example.saga.order.domain.Order;
import com.example.saga.order.repository.OrderRepository;
import com.example.saga.order.service.OrderService;
import com.example.saga.payment.PaymentServiceApplication;
import com.example.saga.payment.domain.Payment;
import com.example.saga.payment.repository.PaymentRepository;
import com.example.saga.reservation.ReservationServiceApplication;
import com.example.saga.reservation.domain.Reservation;
import com.example.saga.reservation.repository.ReservationRepository;
import com.example.saga.restaurant.RestaurantServiceApplication;
import com.example.saga.restaurant.domain.InventoryItem;
import com.example.saga.restaurant.domain.RestaurantTicket;
import com.example.saga.restaurant.repository.InventoryItemRepository;
import com.example.saga.restaurant.repository.RestaurantTicketRepository;

import org.springframework.boot.Banner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.test.context.support.TestPropertySourceUtils;

/**
 * Test harness that boots the four real saga services in a single JVM against a single embedded
 * KRaft broker, each service keeping its own in-memory H2 database.
 *
 * <p>Nothing about the saga is stubbed here. Every step is performed by the production classes:
 * {@code OrderService.createOrder} writes an outbox row, each service's {@code @Scheduled} outbox
 * poller publishes it to Kafka, and the next service's {@code @KafkaListener} consumes it. A step
 * only completes if the event actually crosses the broker, which is what turns the resulting rows
 * into evidence that the distributed flow works.
 *
 * <h2>Why the per-context configuration looks the way it does</h2>
 * <ul>
 * <li>All four services ship their own {@code application.yaml} at the identical classpath location
 * {@code classpath:/application.yaml}. In one JVM every context resolves that same resource to
 * whichever service jar lands first, so a context would silently inherit another service's
 * datasource URL and its {@code app.outbox.*} topic names. The service yaml files are therefore
 * never loaded (two independent ways: an unknown {@code spring.config.name}, plus an inlined
 * property source added ahead of everything Boot loaded) and each context is configured explicitly
 * with the values its own yaml would have given it.</li>
 * <li>All four services also ship {@code db/migration/V1__initial_schema.sql}. Flyway scans the
 * whole classpath, so a single Flyway run would find four version-1 migrations and fail. Flyway is
 * disabled per context and the schema is built by Hibernate instead.</li>
 * <li>{@code spring.sql.init.mode=never}: reservation-service ships a Postgres-specific
 * {@code schema.sql} that Boot would otherwise run against an embedded datasource.</li>
 * <li>{@code server.port=0}: the four services are servlet applications, and their yaml ports do
 * not reach these contexts, so without this they would all try to bind 8080 in the same JVM.</li>
 * <li>{@code spring-kafka} brings no Kafka configuration. Boot's default (de)serializers are
 * byte-array based, while every consumer in the saga listens with a {@code String} payload, so the
 * String (de)serializers each service declares in its yaml are re-supplied here.</li>
 * <li>The embedded broker publishes its bootstrap address into the
 * {@code spring.kafka.bootstrap-servers} system property, so all four contexts find it without an
 * explicit per-context override.</li>
 * </ul>
 */
final class SagaHarness implements AutoCloseable {

    static final String[] SAGA_TOPICS = {
            "order-created-topic",
            "payment-processed-topic",
            "restaurant-approved-topic",
            "restaurant-rejected-topic",
            "reservation-confirmed-topic",
            "reservation-rejected-topic"
    };

    private final EmbeddedKafkaKraftBroker broker;
    private final ConfigurableApplicationContext orderContext;
    private final ConfigurableApplicationContext paymentContext;
    private final ConfigurableApplicationContext restaurantContext;
    private final ConfigurableApplicationContext reservationContext;

    private SagaHarness(EmbeddedKafkaKraftBroker broker,
            ConfigurableApplicationContext orderContext,
            ConfigurableApplicationContext paymentContext,
            ConfigurableApplicationContext restaurantContext,
            ConfigurableApplicationContext reservationContext) {
        this.broker = broker;
        this.orderContext = orderContext;
        this.paymentContext = paymentContext;
        this.restaurantContext = restaurantContext;
        this.reservationContext = reservationContext;
    }

    /**
     * Starts the broker, then the four service contexts, then seeds the restaurant inventory the
     * saga needs in order to allocate (or refuse) an item.
     */
    static SagaHarness start() {
        EmbeddedKafkaKraftBroker kafka = new EmbeddedKafkaKraftBroker(1, 1, SAGA_TOPICS);
        kafka.afterPropertiesSet();

        ConfigurableApplicationContext order = context(OrderServiceApplication.class,
                "jdbc:h2:mem:saga_e2e_order;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DB_CLOSE_ON_EXIT=FALSE",
                "app.outbox.topic=order-created-topic");

        ConfigurableApplicationContext payment = context(PaymentServiceApplication.class,
                "jdbc:h2:mem:saga_e2e_payment;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DB_CLOSE_ON_EXIT=FALSE",
                "app.outbox.topic=payment-processed-topic");

        ConfigurableApplicationContext restaurant = context(RestaurantServiceApplication.class,
                "jdbc:h2:mem:saga_e2e_restaurant;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DB_CLOSE_ON_EXIT=FALSE",
                "app.outbox.approved-topic=restaurant-approved-topic",
                "app.outbox.rejected-topic=restaurant-rejected-topic");

        ConfigurableApplicationContext reservation = context(ReservationServiceApplication.class,
                "jdbc:h2:mem:saga_e2e_reservation;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DB_CLOSE_ON_EXIT=FALSE",
                "app.outbox.confirmed-topic=reservation-confirmed-topic",
                "app.outbox.rejected-topic=reservation-rejected-topic");

        SagaHarness harness = new SagaHarness(kafka, order, payment, restaurant, reservation);
        harness.seedInventory();
        return harness;
    }

    /**
     * Builds one service context.
     *
     * <p>{@code spring.config.name} points Boot at a config file that does not exist, so none of the
     * four services' colliding {@code application.yaml} files is loaded. The inlined source is added
     * by an {@code ApplicationContextInitializer}, which runs <em>after</em> Boot's config loading
     * has finished, and at the front of the environment, so these values win even if a yaml is picked
     * up anyway. No service is given any behavior its own entry point does not already have: the
     * harness starts the same classes production starts, so anything a service cannot do on its own
     * shows up here as a failing saga step.
     */
    private static ConfigurableApplicationContext context(Class<?> application,
            String datasourceUrl, String... serviceSpecificProperties) {
        List<String> inlined = new ArrayList<>(List.of(
                // A distinct database per service: the saga's whole point is that no service can
                // reach another service's tables.
                "spring.datasource.url=" + datasourceUrl,
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                "spring.datasource.password=password",
                "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
                // Four V1 migrations on one classpath cannot coexist (see class doc).
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=create",
                // Boot would otherwise run reservation-service's Postgres schema.sql against H2.
                "spring.sql.init.mode=never",
                // Four servlet applications in one JVM: let each pick a free port.
                "server.port=0",
                // Every consumer in the saga listens with a String payload and the outbox publisher
                // sends one, but Boot's default Kafka (de)serializers are byte-array based. Re-supply
                // the String pair the service yaml files declare (they are not loaded here), and start
                // each group at the earliest offset so no event is skipped.
                "spring.kafka.producer.key-serializer=org.apache.kafka.common.serialization.StringSerializer",
                "spring.kafka.producer.value-serializer=org.apache.kafka.common.serialization.StringSerializer",
                "spring.kafka.consumer.key-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                "spring.kafka.consumer.value-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                "spring.kafka.consumer.auto-offset-reset=earliest",
                // The saga needs its outbox poller running quickly; production defaults to 500ms.
                "app.outbox.polling-delay-ms=100",
                "app.outbox.batch-size=10",
                "app.outbox.send-timeout-ms=10000",
                // kafka-clients' test harness is not an SLF4J binding, so the services' logging
                // config has to be re-supplied here (their yaml files are not loaded).
                "logging.level.root=WARN",
                "logging.level.org.apache.kafka=WARN",
                "logging.level.org.springframework=WARN",
                "logging.level.org.hibernate=WARN",
                "logging.level.com.example.saga=WARN",
                "logging.level.com.example.saga.e2e=INFO"));
        inlined.addAll(List.of(serviceSpecificProperties));

        ApplicationContextInitializer<ConfigurableApplicationContext> pinnedProperties =
                context -> TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
                        context, inlined.toArray(new String[0]));

        return new SpringApplicationBuilder(application)
                .properties("spring.config.name", "saga-e2e")
                .bannerMode(Banner.Mode.OFF)
                .initializers(pinnedProperties)
                .run();
    }

    /**
     * Seeds restaurant inventory through JPA rather than {@code data.sql}: the SQL seed is switched
     * off in every service yaml, and the seeded quantities are exactly what the scenarios depend on
     * (one item plentiful enough to allocate, one item that cannot cover the order).
     */
    private void seedInventory() {
        restaurantContext.getBean(InventoryItemRepository.class).saveAll(List.of(
                InventoryItem.builder().itemCode("MARGHERITA").stockCount(1).build(),
                InventoryItem.builder().itemCode("TRUFFLE").stockCount(1).build(),
                InventoryItem.builder().itemCode("VEGGIE").stockCount(1).build()));
    }

    // ------------------------------------------------------------------ saga participants

    OrderService orders() {
        return orderContext.getBean(OrderService.class);
    }

    // ------------------------------------------------------------------ observable state

    Optional<Order> orderFor(UUID orderId) {
        return orderContext.getBean(OrderRepository.class).findById(orderId);
    }

    Optional<Payment> paymentFor(UUID orderId) {
        return paymentContext.getBean(PaymentRepository.class).findByOrderId(orderId);
    }

    /**
     * The restaurant ticket for an order. {@code RestaurantTicketRepository} exposes only
     * {@code existsByOrderId}, so the row is located through {@code findAll} rather than adding a
     * finder to production code for the sake of a test.
     */
    Optional<RestaurantTicket> ticketFor(UUID orderId) {
        return restaurantContext.getBean(RestaurantTicketRepository.class).findAll().stream()
                .filter(ticket -> orderId.equals(ticket.getOrderId()))
                .findFirst();
    }

    Optional<Reservation> reservationFor(UUID orderId) {
        return reservationContext.getBean(ReservationRepository.class).findByOrderId(orderId);
    }

    int stockOf(String itemCode) {
        return restaurantContext.getBean(InventoryItemRepository.class).findById(itemCode)
                .map(InventoryItem::getStockCount)
                .orElse(0);
    }

    /**
     * Outbox rows still waiting to be published, per service. A saga that has closed has drained
     * all four: every event it produced left its outbox and reached the broker.
     */
    Map<String, Long> outboxDepths() {
        Map<String, Long> depths = new LinkedHashMap<>();
        depths.put("order", orderContext
                .getBean(com.example.saga.order.repository.OutboxRepository.class).count());
        depths.put("payment", paymentContext
                .getBean(com.example.saga.payment.repository.OutboxRepository.class).count());
        depths.put("restaurant", restaurantContext
                .getBean(com.example.saga.restaurant.repository.OutboxRepository.class).count());
        depths.put("reservation", reservationContext
                .getBean(com.example.saga.reservation.repository.OutboxRepository.class).count());
        return depths;
    }

    String snapshot(UUID orderId) {
        return "order=" + describe(orderFor(orderId), Order::getStatus)
                + " payment=" + describe(paymentFor(orderId), Payment::getStatus)
                + " ticket=" + describe(ticketFor(orderId), RestaurantTicket::getStatus)
                + " reservation=" + describe(reservationFor(orderId), Reservation::getStatus)
                + " outboxes=" + outboxDepths();
    }

    private static <T> String describe(Optional<T> entity, Function<T, ?> status) {
        return entity.map(status).map(String::valueOf).orElse("<none>");
    }

    // ------------------------------------------------------------------ teardown

    @Override
    public void close() {
        List<String> failures = new ArrayList<>();
        for (ConfigurableApplicationContext context
                : List.of(orderContext, paymentContext, restaurantContext, reservationContext)) {
            try {
                context.close();
            } catch (Exception e) {
                failures.add(context.getId() + ": " + e);
            }
        }
        try {
            broker.destroy();
        } catch (Exception e) {
            failures.add("embedded broker: " + e);
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException("saga harness did not shut down cleanly: " + failures);
        }
    }
}
