//package com.trading.app.config
//
//import com.trading.app.entity.*
//import com.trading.app.repository.*
//import com.trading.app.service.*
//import org.springframework.beans.factory.annotation.Autowired
//import org.springframework.boot.CommandLineRunner
//import org.springframework.stereotype.Component
//
//import java.time.LocalDate
//
//@Component
//class DataInitializer implements CommandLineRunner {
//
//    @Autowired PartyRepository partyRepository
//    @Autowired ProductRepository productRepository
//    @Autowired TransactionService transactionService
//    @Autowired CashPaymentService cashPaymentService
//    @Autowired PaymentHistoryRepository paymentHistoryRepository
//    @Autowired TransactionRepository transactionRepository
//    @Autowired CashPaymentRepository cashPaymentRepository
//    @Autowired InventoryRepository inventoryRepository
//
//    @Override
//    void run(String... args) throws Exception {
//
//        println "=== RESETTING DATABASE ==="
//
//        paymentHistoryRepository.deleteAll()
//        transactionRepository.deleteAll()
//        cashPaymentRepository.deleteAll()
//        inventoryRepository.deleteAll()
//        partyRepository.deleteAll()
//        productRepository.deleteAll()
//
//        def palmOil = productRepository.save(
//                new Product(name: "Palm Oil", grade: "PREMIUM", unit: "KG")
//        )
//
//        initializeScenario("Mahesh Oil Industries", palmOil)
////        initializeScenario("Guddu", palmOil)
////        initializeScenario("Govind", palmOil)
//    }
//
//    private void initializeScenario(String partyName, Product productName) {
//
//        println "=== INITIALIZING MAHESH SCENARIO (SERVICE BASED) ==="
//
//        // ============================================================
//        // PRODUCT
//        // ============================================================
//
//        def palmOil = productName
//
//        // ============================================================
//        // PARTY
//        // ============================================================
//
//        def mahesh = saveParty(partyName)
//
//        // ============================================================
//        // 1️⃣ WE PAID ₹20,000 ADVANCE (Use CashPaymentService)
//        // ============================================================
//
//        createPayment(mahesh, PaymentType.PAID, 20000G, LocalDate.now())
////        createPayment(mahesh, PaymentType.PAID, 20000G, LocalDate.now().minusDays(15))
//        mahesh = partyRepository.findById(mahesh.id).orElse(null)
//
//        // ============================================================
//        // 2️⃣ PURCHASE 1000 KG @ ₹95
//        // Initial ₹45,000 cash
//        // Use ₹10,000 from advance
//        // ============================================================
//
//        createTransaction(mahesh, palmOil, 1000G, 95G, "PURCHASE", 45000G, 10000G, LocalDate.now())
//
//        // ============================================================
//        // 3️⃣ SALE 800 KG @ ₹100
//        // Initial ₹60,000 received
//        // ============================================================
//
//        createTransaction(mahesh, palmOil, 800G, 100G, "SALE", 60000G, 0G, LocalDate.now())
////        createTransaction(mahesh, palmOil, 800G, 100G, "SALE", 60000G, 0G, LocalDate.now().plusDays(30))
//
//    }
//
//
//
//    void createTransaction(Party partyName, Product productName, BigDecimal quantity, BigDecimal rate,
//        String type, BigDecimal paidAmount, BigDecimal advanceAmount, LocalDate date){
//        def purchaseTransaction = new Transaction(
//                party: partyName,
//                product: productName,
//                transactionDate: date,
//                quantity: quantity,
//                rate: rate,
//                type: type,
//                invoiceNumber: "",
//                vehicleNumber: "",
//                remarks: "Palm Oil",
//                paidAmount: paidAmount
//        )
//
//        transactionService.createTransaction(purchaseTransaction, advanceAmount)
//    }
//
//
//    def saveParty(String partyName){
//        return partyRepository.save(
//                new Party(
//                        name: partyName,
//                        type: "BOTH",
//                        contactPerson: "",
//                        phone: ""
//                )
//        )
//    }
//
//    void createPayment(Party partyName, PaymentType type, BigDecimal amount, LocalDate date){
//        cashPaymentService.createCashPayment(
//                new CashPayment(
//                        party: partyName,
//                        type: type,
//                        amount: amount,
//                        paymentDate: date,
//                        paymentMode: "BANK_TRANSFER",
//                        description: "",
//                        referenceNumber: ""
//                )
//        )
//    }
//}