package com.trading.app.service

import com.trading.app.exception.ValidationException
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertThrows

/** Statements as banks write them. Every name and figure is invented. */
class BankStatementParserTest {

    private static List<String> lines(String csv) {
        new BankStatementParser().parse(csv).lines.collect { "${it.date} ${it.description} ${it.moneyIn == null ? '?' : it.moneyIn ? '+' : '-'}${it.amount}" as String }
    }

    @Test
    void headingsOfManyBanks() {
        [
            'date,description,amount\n2026-04-30,UPI,800\n2026-05-01,RENT,-1200.5',
            'Txn Date,Value Date,Description,Ref No./Cheque No.,Debit,Credit,Balance\n30 Apr 2026,30 Apr 2026,UPI,12,,800.00,900\n1 May 2026,1 May 2026,RENT,13,"1,200.50",,-300.5',
            'Account 123\n\nS No.,Value Date,Transaction Date,Cheque Number,Transaction Remarks,Withdrawal Amount (INR ),Deposit Amount (INR ),Balance (INR )\n1,29/04/2026,30/04/2026,-,UPI,0.00,800.00,900\n2,02/05/2026,01/05/2026,-,RENT,1200.50,0.00,-300.5',
            'Tran Date,CHQNO,PARTICULARS,DR,CR,BAL,SOL\n30-04-2026,,UPI,,800.00,900,1\n01-05-2026,,RENT,1200.50,,-300.5,1',
            'Sl. No.,Transaction Date,Value Date,Description,Chq / Ref No.,Amount,Dr / Cr,Balance,Dr / Cr\n1,30-04-2026,30-04-2026,UPI,1,800.00,CR,900,CR\n2,01-05-2026,01-05-2026,RENT,2,"1,200.50",DR,300.5,DR',
            'Date;Narration;Amount\n30.04.26;UPI;₹ 800.00 Cr\n01.05.26;RENT;Rs.1,200.50 Dr',
            '\uFEFFDate\tDetails\tWithdrawals\tDeposits\n30-Apr-26\tUPI\t\t800\n01-May-26 10:15\tRENT\t1200.50\t'
        ].each { csv -> assert lines(csv) == ['2026-04-30 UPI +800.00', '2026-05-01 RENT -1200.50']: csv }
    }

    @Test
    void directionStaysOpenWhenTheFileDoesNotTell() { assert lines('date,description,amount\n2026-04-30,UPI,800\n2026-05-01,RENT,1200') == ['2026-04-30 UPI ?800.00', '2026-05-01 RENT ?1200.00'] }

    @Test
    void directionOnlyFromWordsThatTellIt() {
        ['Cheque', 'Cash', 'Card', 'Charges', 'CLG', 'Cash Withdrawal', 'Direct Credit', ''].each { assert lines("Date,Narration,Amount,Txn Type,Balance\n01/04/2026,x,500.00,${it},9500") == ['2026-04-01 x ?500.00']: it }
        [DEP: '+', 'Cr.': '+', Credit: '+', DR: '-', Withdrawal: '-'].each { word, sign -> assert lines("Date,Narration,Amount,Txn Type,Balance\n01/04/2026,x,500.00,${word},9500") == ["2026-04-01 x ${sign}500.00"]: word }
        assert lines('Date,Narration,Dr/Cr,Amount,Balance,Dr/Cr\n01/04/2026,x,DR,500.00,9500.00,CR') == ['2026-04-01 x -500.00']
        assert lines('Date,Narration,Txn Type,Amount,Dr/Cr,Balance\n01/04/2026,x,NEFT,500.00,DR,9500.00') == ['2026-04-01 x -500.00']
        assert lines('Date,Narration,Amount,Balance,Dr/Cr\n01/04/2026,x,500.00,9500.00,CR') == ['2026-04-01 x ?500.00']
        assert lines('date,description,amount\n2026-04-01,x,−500.00\n2026-04-02,y,7') == ['2026-04-01 x -500.00', '2026-04-02 y +7.00']
        assert lines('Date,Narration,Debit Card No,Debit,Credit\n01/04/2026,x,4321,,500.00') == ['2026-04-01 x +500.00']
    }

    @Test
    void aRowWithACellTooManyIsNotTrusted() {
        def read = new BankStatementParser().parse('Date,Narration,Ref,Value Dt,Withdrawal,Deposit,Balance\n01/04/26,NEFT ABC, TRADERS,R1,01/04/26,500.00,,9500.00\n02/04/26,UPI,R2,02/04/26,,5.00,9505.00\n')
        assert read.lines*.description == ['UPI'] && read.leftOut.size() == 1 && read.leftOut[0].contains('NEFT ABC')
        read = new BankStatementParser().parse('Date,Narration,Withdrawal,Deposit\n01/04/2026,NEFT ABC, TRADERS,500.00,\n01/04/2026,UPI,20,000.00,\n02/04/2026,UPI,,5.00\n')
        assert read.lines*.description == ['UPI'] && read.lines[0].amount == 5 && read.leftOut.size() == 2
        assert lines('Date,Narration,Withdrawal,Deposit\n' + (1..4).collect { "0${it}/04/2026,UPI,,5.00," }.join('\n')).size() == 4, 'an empty cell at the end of every row'
        assert assertThrows(ValidationException, { lines('Date,Narration,Withdrawal,Deposit,Balance\n01/04/2026,A, B,500.00,,9\n') }).message.contains('more cells')
    }

    @Test
    void rowsThatAreNoLines() {
        def read = new BankStatementParser().parse('Date,Narration,Withdrawal Amt.,Deposit Amt.,Closing Balance\n01/04/26,OPENING BALANCE,,,500.00\n02/04/26,UPI,,5.00,505.00\n31/02/26,NO SUCH DAY,,5.00,1\n,,,,\n*****,,,,\n,Closing balance,,,505.00\n')
        assert read.lines*.description == ['UPI'] && read.leftOut.size() == 3 && read.leftOut[0].contains('OPENING BALANCE')
    }

    @Test
    void filesThatAreNoStatement() {
        ['', 'hello\nworld', 'date,description\n2026-04-30,UPI', 'date,description,amount\nsoon,UPI,abc', 'date,description,amount\n2026-04-30,"UPI,8', 'name,amount\nA,5', 'date,description,amount\n04/05/2026,x,5\n04/30/2026,y,5'].each { csv ->
            assertThrows(ValidationException, { new BankStatementParser().parse(csv) }, csv)
        }
    }
}
