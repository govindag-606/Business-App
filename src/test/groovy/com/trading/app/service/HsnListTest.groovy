package com.trading.app.service

import org.junit.jupiter.api.Test

class HsnListTest {

    private static final HsnList LIST = new HsnList()
    private static List<String> codes(String asked) { LIST.find(asked)*.code }

    @Test
    void theListIsComplete() {
        List<String> all = HsnListTest.getResourceAsStream('/hsn-sac.tsv').readLines('UTF-8').drop(1)
        assert all.size() > 22000
        assert all.every { it ==~ /\d{4}(\d{2}){0,2}\t\S.*/ }
        assert all.collect { it.split('\t')[0] }.with { it == it.toSorted().unique() }
        assert !all.any { it.contains('_x000D_') || it.contains('~') || it.contains('AKASH') }
    }

    @Test
    void wordsFindTheGoodsAndNotWhatOnlyNamesThem() {
        ['soya oil': '1507', 'Fortune Soya Refined Oil 15 Ltr': '1507', 'Mustard Oil': '1514', rice: '1006', salt: '2501', tea: '0902', cement: '2523', 'wheat flour': '1101', soaps: '3401', biscuit: '1905'].each { asked, code ->
            assert codes(asked)[0] == code: asked
        }
        ['Groundnut Oil 15 Ltr': '1508', groundnut: '1202', peanuts: '1202', gram: '0713', almond: '080211', 'Cashew nuts': '0801', soyabean: '1507', 'Atta 5 Kg': '1101', 'Moong Dal': '0713', besan: '1106', haldi: '0910',
         'Sarson ka Tel': '1514', 'til oil': '1515', 'Til ka Tel': '1515', 'sesame oil': '1515', 'Jowar Atta': '1102', 'Bajra Atta': '1102', 'Tata Tea Gold': '0902', 'Dhania Powder': '0909', 'Salt KG': '2501', 'Sugar Ton': '17', chini: '1701', namak: '2501', toothpaste: '330610', notebook: '4820'].each { asked, code -> assert codes(asked)[0].startsWith(code): "${asked}: ${codes(asked).take(4)}" }
        ['Red Chilli': '0904', 'Dhania Powder 100 g': '0909', 'Silver': '7106', 'Chilli Sauce': '2103', 'Surf Excel Washing Powder': '34', 'Green Gram': '0713'].each { asked, code -> assert codes(asked)[0].startsWith(code): "${asked}: ${codes(asked).take(4)}" }
        // What is named last is the thing, a colour is not; "bar" is not the start of "barley".
        ['Cattle Feed': '2309', 'PVC Pipe': '3917', 'Cow Ghee': '0405', 'Bath Soap': '3401', 'Hair Oil': '3305', 'Black Salt': '2501', 'Dry Fruits': '0813', 'TMT Bar': '721', 'LED Bulb': '853', 'Leather Shoes': '6403', 'Office Chair': '9401', 'Car Battery': '8507',
         'Mobile Charger': '8', 'Green Tea': '0902', 'White Cement': '2523', 'Ice Cream': '2105', 'Bed Sheet': '6302', 'Detergent Powder': '3402', Potato: '0701', 'Tata Salt': '2501'].each { asked, code -> assert codes(asked)[0].startsWith(code): "${asked}: ${codes(asked).take(4)}" }
        // The pack says nothing about what is in it, unless it is what is sold.
        ['Rice 25 Kg Bag': '1006', 'Cement 50 Kg Bag': '2523', 'Wheat Bag': '1001', 'Salt Bag': '2501', 'Fortune Soya Oil Tin': '1507', 'Mustard Oil Tin': '1514', 'Ghee 15 Kg Tin': '0405', 'Biscuit Box': '1905', 'Tea Box': '0902', 'Soap Box': '3401', 'Sugar 50 Kg Bag': '1701', Sugar: '1701',
         'Paper Bag': '4819', 'School Bag': '4202', 'Glass Bottle': '7010', 'Tata Jute Bag': '6305', 'Battery Charger': '8504', 'Table Fan': '84', 'Table Salt': '2501', 'Butter Milk': '040', 'Water Meter': '9028', 'Sugar Candy': '1704'].each { asked, code -> assert codes(asked)[0].startsWith(code): "${asked}: ${codes(asked).take(4)}" }
        assert codes('Mobile Charger').contains('85044030') && codes('Milk Powder Packet') == codes('Milk Powder') && codes('Oil Tin') == codes('Oil') && codes('Milk Powder').take(2).any { it.startsWith('0402') } && codes('Gold Ring').take(2).contains('7113') && codes('Green Tea').find { it.length() > 4 }.startsWith('0902')
        assert codes('Makka Atta').take(2).contains('110220')
        assert codes('Bengal Gram')[0] == '07132020' && codes('Green Gram') == codes('moong')
        assert codes('basmati').every { it.startsWith('1006') }
        assert codes('sugar').take(3).contains('1701')
        assert LIST.find('ghee') == [[code: '04059020', text: 'Ghee', under: LIST.find('0405')[0].text]]
    }

    /** A shop word that leads to nothing would be worse than none. */
    @Test
    void everyShopWordIsInTheList() {
        HsnList.ALSO.each { word, official -> assert codes(word) && codes(word) == codes(official): word }
    }

    @Test
    void digitsFindTheCodeAndTheFinerOnes() {
        assert codes('1507') == ['1507', '150710', '15071000', '150790', '15079010', '15079090']
        assert codes('1507 90.10') == ['15079010']
        assert codes('9954')[0] == '9954' && LIST.find('995411')[0].under == 'Construction services'
        assert codes('15').size() == 40
        ['12345', 'zzzz', '', null, '15 kg', '5 ltr', '50 gram'].each { assert codes(it) == []: it }
    }
}
