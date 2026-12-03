/* Copyright (C) 2023  Olga Yakovleva <olga@rhvoice.org> */

/* This program is free software: you can redistribute it and/or modify */
/* it under the terms of the GNU Lesser General Public License as published by */
/* the Free Software Foundation, either version 2.1 of the License, or */
/* (at your option) any later version. */

/* This program is distributed in the hope that it will be useful, */
/* but WITHOUT ANY WARRANTY; without even the implied warranty of */
/* MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the */
/* GNU Lesser General Public License for more details. */

/* You should have received a copy of the GNU Lesser General Public License */
/* along with this program.  If not, see <https://www.gnu.org/licenses/>. */

#include <iterator>
#include "core/path.hpp"
#include "core/utterance.hpp"
#include "core/relation.hpp"
#include "core/item.hpp"
#include "core/arabic.hpp"

namespace RHVoice
{
  arabic_info::arabic_info(const std::string& data_path,const std::string& userdict_path):
    language_info("Arabic",data_path,userdict_path)
  {
    set_alpha2_code("ar");
    set_alpha3_code("ara");
    register_letter_range(0x621,26);
    register_letter_range(0x641,10);
    register_letter(0x640);
    register_letter(0x622);
    register_letter(0x623);
    register_letter(0x625);
    register_letter(0x671);
    for(unsigned int cp=0x64b;cp<=0x652;++cp)
      register_sign(cp);
    register_sign(0x670);
    register_vowel_letter(0x627);
    register_vowel_letter(0x648);
    register_vowel_letter(0x64a);
    register_vowel_letter(0x649);
  }

  std::shared_ptr<language> arabic_info::create_instance() const
  {
    return std::shared_ptr<language>(new arabic(*this));
  }

  arabic::arabic(const arabic_info& info_):
    language(info_),
    info(info_),
    g2p_fst(path::join(info_.get_data_path(),"g2p.fst"))
  {
    get_hts_labeller().define_extra_phonetic_feature("emphatic");
  }

  void arabic::decode_as_word(item& token,const std::string& token_name) const
  {
    item& word=token.append_child();
    word.set("name",token_name);
  }

  void arabic::decode_as_letter_sequence(item& token,const std::string& token_name) const
  {
    str::utf8_string_iterator cur=str::utf8_string_begin(token_name);
    str::utf8_string_iterator end=str::utf8_string_end(token_name);
    while(cur!=end)
      {
        str::utf8_string_iterator next=cur;
        ++next;
        spell_fst.translate(cur,next,token.back_inserter());
        cur=next;
      }
  }

  std::vector<std::string> arabic::get_word_transcription(const item& word) const
  {
    std::vector<std::string> transcription;
    const std::string& name=word.get("name").as<std::string>();
    std::vector<std::string> chars;
    str::utf8explode(name,std::back_inserter(chars));
    g2p_fst.translate(chars.begin(),chars.end(),std::back_inserter(transcription));
    return transcription;
  }

  void arabic::post_lex(utterance& u) const
  {
    relation& sylstruct_rel=u.get_relation("SylStructure");
    for(relation::iterator word_iter(sylstruct_rel.begin());word_iter!=sylstruct_rel.end();++word_iter)
      {
        int num_syls=0;
        for(item::iterator syl_iter(word_iter->begin());syl_iter!=word_iter->end();++syl_iter)
          ++num_syls;
        if(num_syls==0)
          continue;
        if(num_syls==1)
          word_iter->first_child().set<std::string>("stress","1");
        else
          {
            item& last_syl=word_iter->last_child();
            if(last_syl.has_prev())
              last_syl.prev().set<std::string>("stress","1");
            else
              last_syl.set<std::string>("stress","1");
          }
      }
  }
}
