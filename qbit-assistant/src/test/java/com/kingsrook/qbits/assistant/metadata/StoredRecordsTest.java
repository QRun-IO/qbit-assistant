/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * Copyright 2026 Kingsrook, LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.kingsrook.qbits.assistant.metadata;


import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A record being saved is paired with its stored row whatever type its key
 ** arrives as: text from a request's path, or the type of the key field from
 ** a caller (or a QQQ version) that already made it so.
 *******************************************************************************/
class StoredRecordsTest
{
   private static final String INTEGER_KEY = "integerKey";
   private static final String LONG_KEY    = "longKey";
   private static final String TEXT_KEY    = "textKey";



   /*******************************************************************************
    ** An update of one of three tables that differ only in the type of their
    ** key.
    *******************************************************************************/
   private static UpdateInput update(String tableName)
   {
      UpdateInput input = new UpdateInput();
      input.setTableMetaData(switch(tableName)
      {
         case INTEGER_KEY -> table(tableName, "id", QFieldType.INTEGER);
         case LONG_KEY -> table(tableName, "id", QFieldType.LONG);
         default -> table(tableName, "code", QFieldType.STRING);
      });
      return (input);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QTableMetaData table(String name, String keyField, QFieldType keyType)
   {
      return (new QTableMetaData().withName(name).withPrimaryKeyField(keyField)
         .withField(new QFieldMetaData(keyField, keyType))
         .withField(new QFieldMetaData("name", QFieldType.STRING).withLabel("Name"))
         .withField(new QFieldMetaData("quantity", QFieldType.INTEGER).withLabel("Quantity"))
         .withField(new QFieldMetaData("price", QFieldType.DECIMAL).withLabel("Price"))
         .withField(new QFieldMetaData("enabled", QFieldType.BOOLEAN))
         .withField(new QFieldMetaData("seenAt", QFieldType.DATE_TIME).withLabel("Seen At")));
   }



   /*******************************************************************************
    ** An integer key and a long key: the stored row is found for the key as
    ** text, as an Integer and as a Long; a key of another row, no key, and
    ** text that is no key find none.
    *******************************************************************************/
   @Test
   void aRecordIsPairedWithItsStoredRowWhateverTypeItsKeyArrivesAs()
   {
      for(String tableName : List.of(INTEGER_KEY, LONG_KEY))
      {
         Serializable  storedKey = tableName.equals(INTEGER_KEY) ? (Serializable) 41 : (Serializable) 41L;
         QRecord       row       = new QRecord().withValue("id", storedKey).withValue("name", "Widget");
         StoredRecords stored    = StoredRecords.of(update(tableName), Optional.of(List.of(row, new QRecord().withValue("name", "A row without a key"))));

         for(Serializable key : List.<Serializable>of("41", 41, 41L))
         {
            assertThat(stored.of(new QRecord().withValue("id", key))).as(tableName + ", key " + key.getClass().getSimpleName()).isSameAs(row);
         }
         assertThat(stored.of(new QRecord().withValue("id", "42"))).isNull();
         assertThat(stored.of(new QRecord().withValue("id", "forty-one"))).as("text that is no key").isNull();
         assertThat(stored.of(new QRecord().withValue("name", "No key"))).isNull();
      }
   }



   /*******************************************************************************
    ** A text key is compared as the text it is: "007" is not 7.
    *******************************************************************************/
   @Test
   void aTextKeyIsNeverReadAsANumber()
   {
      QRecord       row    = new QRecord().withValue("code", "007");
      StoredRecords stored = StoredRecords.of(update(TEXT_KEY), Optional.of(List.of(row)));
      assertThat(stored.of(new QRecord().withValue("code", "007"))).isSameAs(row);
      assertThat(stored.of(new QRecord().withValue("code", "7"))).isNull();
   }



   /*******************************************************************************
    ** The merged record is the stored row with the values being saved laid
    ** over it, each as the type of its field; the record being saved is not
    ** changed, a value sent as nothing blanks the field, and a name that is no
    ** field is passed on as it is.
    *******************************************************************************/
   @Test
   void theMergedRecordIsTheStoredRowWithTheSavedValuesAsTheirFieldsTypes()
   {
      QRecord row = new QRecord().withValue("id", 41).withValue("name", "Widget").withValue("quantity", 5).withValue("price", new BigDecimal("19.99")).withValue("enabled", true);
      StoredRecords stored = StoredRecords.of(update(INTEGER_KEY), Optional.of(List.of(row)));

      QRecord saved  = new QRecord().withValue("id", "41").withValue("quantity", "7").withValue("enabled", "false").withValue("seenAt", "2026-11-20T10:15:30Z")
         .withValue("name", null).withValue("notAField", "12");
      QRecord merged = stored.merged(saved);

      assertThat(merged.getValue("id")).isEqualTo(41);
      assertThat(merged.getValue("quantity")).isEqualTo(7);
      assertThat(merged.getValue("enabled")).isEqualTo(false);
      assertThat(merged.getValue("seenAt")).isEqualTo(Instant.parse("2026-11-20T10:15:30Z"));
      assertThat(merged.getValue("price")).as("kept from the stored row").isEqualTo(new BigDecimal("19.99"));
      assertThat(merged.getValues()).containsEntry("name", null);
      assertThat(merged.getValue("notAField")).isEqualTo("12");
      assertThat(saved.getValue("quantity")).as("the record being saved is as it came").isEqualTo("7");
      assertThat(saved.getErrors()).isEmpty();
      assertThat(row.getValue("quantity")).as("and so is the stored row").isEqualTo(5);

      QRecord inserted = stored.merged(new QRecord().withValue("quantity", "3"));
      assertThat(inserted.getValues()).as("an insert has no stored row").containsOnlyKeys("quantity");
      assertThat(inserted.getValue("quantity")).isEqualTo(3);
   }



   /*******************************************************************************
    ** A value that cannot be read as the type of its field is refused on the
    ** record being saved, by the field's name and without the value, and the
    ** merged record keeps the stored value.
    *******************************************************************************/
   @Test
   void aValueThatIsNotOfItsFieldsTypeIsRefused()
   {
      QRecord       row    = new QRecord().withValue("id", 41).withValue("quantity", 5).withValue("enabled", true);
      StoredRecords stored = StoredRecords.of(update(INTEGER_KEY), Optional.of(List.of(row)));

      QRecord saved  = new QRecord().withValue("id", 41).withValue("quantity", "a-great-many").withValue("price", "a-great-many");
      QRecord merged = stored.merged(saved);

      assertThat(saved.getErrors()).extracting(error -> error.getMessage()).containsExactly("The value given for Quantity is not valid.", "The value given for Price is not valid.");
      assertThat(merged.getValue("quantity")).isEqualTo(5);
      assertThat(merged.getValue("price")).isNull();
   }



   /*******************************************************************************
    ** Two values differ only when they differ as the type of their field: text
    ** and the number it spells do not, nor do two decimals of different scale.
    *******************************************************************************/
   @Test
   void valuesAreComparedAsTheTypeOfTheirField()
   {
      StoredRecords stored = StoredRecords.of(update(INTEGER_KEY), Optional.empty());
      QRecord       row    = new QRecord().withValue("quantity", 5).withValue("price", new BigDecimal("19.90")).withValue("enabled", true).withValue("name", "Widget");

      assertThat(stored.differs(row, new QRecord().withValue("quantity", "5"), "quantity")).isFalse();
      assertThat(stored.differs(row, new QRecord().withValue("quantity", 5L), "quantity")).isFalse();
      assertThat(stored.differs(row, new QRecord().withValue("quantity", "6"), "quantity")).isTrue();
      assertThat(stored.differs(row, new QRecord().withValue("price", "19.9"), "price")).isFalse();
      assertThat(stored.differs(row, new QRecord().withValue("price", "19.91"), "price")).isTrue();
      assertThat(stored.differs(row, new QRecord().withValue("enabled", "true"), "enabled")).isFalse();
      assertThat(stored.differs(row, new QRecord().withValue("enabled", "false"), "enabled")).isTrue();
      assertThat(stored.differs(row, new QRecord(), "name")).as("a value against none").isTrue();
      assertThat(stored.differs(new QRecord(), new QRecord(), "name")).isFalse();
      assertThat(stored.differs(row, new QRecord().withValue("quantity", "many"), "quantity")).as("text that is no number is not the number").isTrue();
      assertThat(stored.differs(new QRecord().withValue("quantity", "many"), new QRecord().withValue("quantity", "many"), "quantity")).as("and is not known to be the same as itself").isTrue();
   }



   /*******************************************************************************
    ** With no table to read the types from, keys and values are taken as
    ** they come.
    *******************************************************************************/
   @Test
   void withoutATableValuesAreTakenAsTheyCome()
   {
      QRecord       row    = new QRecord().withValue("id", 41).withValue("name", "Widget");
      StoredRecords stored = StoredRecords.of(new RunProcessInput(), Optional.of(List.of(row)));

      assertThat(stored.of(new QRecord().withValue("id", 41))).isSameAs(row);
      assertThat(stored.of(new QRecord().withValue("id", "41"))).isNull();
      assertThat(stored.merged(new QRecord().withValue("id", 41).withValue("quantity", "7")).getValue("quantity")).isEqualTo("7");
   }
}
